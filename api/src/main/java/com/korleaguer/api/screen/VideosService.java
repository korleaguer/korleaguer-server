package com.korleaguer.api.screen;

import com.korleaguer.api.game.GameLine;
import com.korleaguer.api.game.GameLineAssembler;
import com.korleaguer.api.game.HighlightTitles;
import com.korleaguer.api.offseason.OffSeasonFinder;

import com.korleaguer.config.CurrentSeason;
import com.korleaguer.config.ResponseCaches;
import com.korleaguer.domain.Appearance;
import com.korleaguer.domain.AppearanceRepository;
import com.korleaguer.domain.GameDetail;
import com.korleaguer.domain.GameRecap;
import com.korleaguer.domain.GameRecapRepository;
import com.korleaguer.domain.Player;
import com.korleaguer.domain.PlayerGameDetail;
import com.korleaguer.domain.PlayerGameDetailRepository;
import com.korleaguer.domain.PlayerRepository;
import com.korleaguer.domain.SeasonType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

import java.time.Clock;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 영상(쇼츠) 메뉴의 하이라이트 목록(GET /api/videos, 이슈 #516). DB만 읽는다(ARCHITECTURE.md §3).
 * <ul>
 *   <li>하이라이트는 수집(ingest.GameDetailIngest)이 선수 × 경기 상세(player_game_detail)에 받아 둔 것이다. 여기서 MLB를 부르지 않는다.</li>
 *   <li>지금 선수들의 메이저 기록(정규시즌·포스트시즌)이 있는 경기의 상세를 시즌을 가리지 않고 본다(이슈 #594). 지난 시즌 경기는
 *       수집(ingest.PastSeasonRefresher)이 2019 시즌부터 넣는다. 마이너 경기는 영상이 없다.</li>
 *   <li>한국어 제목은 경기 상세처럼 번역 표에서 응답 때 붙인다(아직 없으면 null).</li>
 *   <li>영상 스위치(korleaguer.videos.enabled)를 끄면 빈 목록이다(경기 상세와 같은 스위치).</li>
 *   <li>영상이 있는 경기의 전체 하이라이트(game_recap)를 경기마다 하나씩 따로 준다(recaps, 이슈 #629).</li>
 *   <li>순서는 장면 종류 순이다(order, 이슈 #566). 시즌 중인지는 홈과 같은 기준(OffSeasonFinder.inSeason)으로 본다.</li>
 * </ul>
 * 응답은 하나라 통째로 캐시한다(ResponseCaches.VIDEOS_CACHE, 데이터가 바뀌면 ResponseCaches가 비운다). 시즌 중인지는 데이터
 * 쓰기 없이도 바뀐다(마지막 경기 뒤 7일). 그 변화는 날짜가 바뀔 때 캐시를 모두 비우는 CacheWarmer.clearIfTimeChanged가 하루 안에
 * 맞춘다.
 */
@Service
@Transactional(readOnly = true)
public class VideosService {

    private static final Logger log = LoggerFactory.getLogger(VideosService.class);

    private static final Set<String> SEASON_TYPES =
            Set.of(SeasonType.REGULAR.stored(), SeasonType.POSTSEASON.stored());

    private final PlayerRepository players;
    private final AppearanceRepository appearances;
    private final PlayerGameDetailRepository details;
    private final GameRecapRepository recaps;
    private final GameLineAssembler gameLines;
    private final HighlightTitles highlightTitles;
    private final CurrentSeason currentSeason;
    private final OffSeasonFinder offSeasons;
    private final Clock clock;
    private final JsonMapper json;
    private final boolean videos;

    public VideosService(PlayerRepository players, AppearanceRepository appearances,
                         PlayerGameDetailRepository details, GameRecapRepository recaps,
                         GameLineAssembler gameLines,
                         HighlightTitles highlightTitles, CurrentSeason currentSeason, OffSeasonFinder offSeasons,
                         Clock clock, JsonMapper json,
                         @Value("${korleaguer.videos.enabled:true}") boolean videos) {
        this.players = players;
        this.appearances = appearances;
        this.details = details;
        this.recaps = recaps;
        this.gameLines = gameLines;
        this.highlightTitles = highlightTitles;
        this.currentSeason = currentSeason;
        this.offSeasons = offSeasons;
        this.clock = clock;
        this.json = json;
        this.videos = videos;
    }

    @Cacheable(cacheNames = ResponseCaches.VIDEOS_CACHE, key = "'all'")
    public VideosResponse find() {
        int season = currentSeason.current();
        if (!videos) {
            return new VideosResponse(season, List.of(), List.of());
        }
        List<Long> playerIds = players.findAll().stream().map(Player::getId).toList();
        Map<PlayerGame, Appearance> played = new HashMap<>();
        for (Appearance appearance : appearances.findAllSeasons(playerIds, SEASON_TYPES)) {
            played.put(new PlayerGame(appearance.getPlayer().getId(), appearance.getGame().getGamePk()), appearance);
        }
        if (played.isEmpty()) {
            return new VideosResponse(season, List.of(), List.of());
        }

        List<Found> found = new ArrayList<>();
        List<Long> gamePks = played.keySet().stream().map(PlayerGame::gamePk).distinct().toList();
        for (PlayerGameDetail saved : details.findByGamePkIn(gamePks)) {
            Appearance appearance = played.get(new PlayerGame(saved.getPlayerId(), saved.getGamePk()));
            if (appearance == null) {
                continue;
            }
            List<GameDetail.GameHighlight> highlights = highlightsOf(saved);
            if (!highlights.isEmpty()) {
                found.add(new Found(gameLines.playedLine(appearance), highlights));
            }
        }
        // 장면 종류는 한국어 제목으로 나누므로 제목을 붙인 뒤에 순서를 정한다
        return new VideosResponse(season,
                order(withKoreanTitles(flatten(found)), season, offSeasons.inSeason(clock.instant())), recapsOf(found));
    }

    /** 영상이 있는 경기들의 전체 하이라이트(이슈 #629). 아직 안 받았거나 MLB에 없는 경기는 뺀다 */
    private List<VideosResponse.Recap> recapsOf(List<Found> found) {
        List<Long> gamePks = found.stream().map(f -> f.line().gameId()).distinct().toList();
        return recaps.findByGamePkIn(gamePks).stream()
                .filter(GameRecap::hasVideo)
                .sorted(Comparator.comparingLong(GameRecap::getGamePk).reversed())
                .map(r -> new VideosResponse.Recap(r.getGamePk(), r.toHighlight()))
                .toList();
    }

    /**
     * 최신 경기부터, 같은 경기는 선수 번호 순. 한 선수 한 경기 안에서는 저장된 순서(MLB에 올라온 순서) 그대로 펼친다.
     * order가 같은 자리끼리는 이 순서를 지킨다
     */
    static List<VideosResponse.Video> flatten(List<Found> found) {
        return found.stream()
                .sorted(Comparator.comparing((Found f) -> f.line().startTimeKst()).reversed()
                        .thenComparingLong(f -> f.line().playerId()))
                .flatMap(f -> f.highlights().stream().map(h -> VideosResponse.Video.of(f.line(), h)))
                .toList();
    }

    /**
     * 영상 메뉴 순서(이슈 #566, 재구성 시안 2026-12-13): 장면 종류 순(끝내기 → 홈런 → 안타·타점 → 수비·기타 → 땅볼·희생 → ABS),
     * 같은 종류 안에서는 최신 경기부터. 한 선수 한 경기에서는 장면이 가장 앞인 영상 하나만 제 자리에 두고(같으면 먼저 올라온 것),
     * 나머지는 수비·기타와 땅볼·희생 사이로 보낸다(땅볼·희생과 ABS는 그 종류 맨 뒤). 같은 경기 영상이 앞에 몰리지 않게 한다.
     * 비시즌에는 모든 시즌을 섞어 위 순서로 둔다. 시즌 중이면 이번 시즌(season) 영상이 먼저고 그 안에서는 경기 날짜(한국 시각)가 먼저다:
     * 늦은 날부터, 같은 날 안에서만 위 순서. 지난 시즌 영상은 그 뒤에 위 순서로 잇는다(개막 직후 새 영상이 적을 때 화면이 비지 않게).
     * 나머지가 같으면 flatten 순서를 지킨다. 비시즌 2026 운영 영상 180개로 첫 장이 김하성 8월 27일 끝내기 안타다
     */
    static List<VideosResponse.Video> order(List<VideosResponse.Video> videos, int season, boolean inSeason) {
        Map<PlayerGame, VideosResponse.Video> leads = new HashMap<>();
        for (VideosResponse.Video video : videos) {
            leads.merge(key(video), video, (kept, next) -> next.scene().ordinal() < kept.scene().ordinal() ? next : kept);
        }
        Comparator<VideosResponse.Video> bySlot = Comparator.comparingInt(v -> slot(v, leads.get(key(v)) == v));
        Comparator<VideosResponse.Video> sceneFirst = bySlot
                .thenComparing(Comparator.comparing((VideosResponse.Video v) -> v.game().startTimeKst()).reversed());
        Comparator<VideosResponse.Video> order = inSeason
                ? Comparator.comparing((VideosResponse.Video v) -> seasonDay(v, season)).reversed()
                        .thenComparing(sceneFirst)
                : sceneFirst;
        List<VideosResponse.Video> sorted = new ArrayList<>(videos);
        sorted.sort(order); // 안정 정렬이라 같은 자리는 flatten 순서 그대로다
        return List.copyOf(sorted);
    }

    /** 이번 시즌 영상이면 경기 날짜, 지난 시즌이면 가장 이른 날(모두 같은 자리라 이번 시즌 뒤에서 장면 순으로 선다) */
    private static LocalDate seasonDay(VideosResponse.Video video, int season) {
        LocalDate day = video.game().startTimeKst().toLocalDate();
        return day.getYear() == season ? day : LocalDate.MIN;
    }

    /**
     * 정렬 자리. 경기 대표 영상은 장면 종류마다 짝수 자리(0, 2, … 10), 나머지 영상은 수비·기타(6)와 땅볼·희생(8) 사이인 7,
     * 땅볼·희생과 ABS는 그 종류 대표들 바로 뒤(9, 11)
     */
    private static int slot(VideosResponse.Video video, boolean lead) {
        int scene = video.scene().ordinal();
        if (lead) {
            return scene * 2;
        }
        return scene <= VideoScene.FIELDING.ordinal() ? VideoScene.FIELDING.ordinal() * 2 + 1 : scene * 2 + 1;
    }

    private static PlayerGame key(VideosResponse.Video video) {
        return new PlayerGame(video.game().playerId(), video.game().gameId());
    }

    /** 한국어 제목을 붙인다. 번역 표를 한 번만 묻는다. 제목이 빈 영상은 그대로 둔다(번역 표는 빈 제목을 묻지 않는다) */
    private List<VideosResponse.Video> withKoreanTitles(List<VideosResponse.Video> videos) {
        Map<String, String> korean = highlightTitles.koreanOf(
                videos.stream().map(v -> v.highlight().title()).toList());
        return videos.stream()
                .map(v -> v.highlight().title() == null ? v
                        : VideosResponse.Video.of(v.game(), v.highlight().withTitleKo(korean.get(v.highlight().title()))))
                .toList();
    }

    /** 저장된 상세 JSON의 하이라이트. 못 읽거나 JSON null이면 빈 목록(경기 상세 API가 '상세 없음'으로 보는 것과 같다) */
    private List<GameDetail.GameHighlight> highlightsOf(PlayerGameDetail saved) {
        try {
            GameDetail detail = json.readValue(saved.getPayload(), GameDetail.class);
            return detail == null || detail.highlights() == null ? List.of() : detail.highlights();
        } catch (JacksonException e) {
            log.warn("game detail {} for player {}: stored JSON is unreadable", saved.getGamePk(),
                    saved.getPlayerId(), e);
            return List.of();
        }
    }

    private record PlayerGame(long playerId, long gamePk) {
    }

    /** 선수 한 명 경기 한 개와 그 하이라이트 */
    record Found(GameLine line, List<GameDetail.GameHighlight> highlights) {
    }
}
