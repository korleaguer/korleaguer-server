package com.korleaguer.api.screen;

import com.korleaguer.api.game.GameLine;
import com.korleaguer.api.game.GameLineAssembler;
import com.korleaguer.api.game.HighlightTitles;

import com.korleaguer.config.CurrentSeason;
import com.korleaguer.config.ResponseCaches;
import com.korleaguer.domain.Appearance;
import com.korleaguer.domain.AppearanceRepository;
import com.korleaguer.domain.GameDetail;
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
 *   <li>그 시즌 우리 선수 메이저 기록(정규시즌·포스트시즌)이 있는 경기의 상세만 본다. 마이너 경기는 영상이 없다.</li>
 *   <li>한국어 제목은 경기 상세처럼 번역 표에서 응답 때 붙인다(아직 없으면 null).</li>
 *   <li>영상 스위치(korleaguer.videos.enabled)를 끄면 빈 목록이다(경기 상세와 같은 스위치).</li>
 * </ul>
 * 응답은 하나라 통째로 캐시한다(ResponseCaches.VIDEOS_CACHE, 데이터가 바뀌면 ResponseCaches가 비운다).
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
    private final GameLineAssembler gameLines;
    private final HighlightTitles highlightTitles;
    private final CurrentSeason currentSeason;
    private final JsonMapper json;
    private final boolean videos;

    public VideosService(PlayerRepository players, AppearanceRepository appearances,
                         PlayerGameDetailRepository details, GameLineAssembler gameLines,
                         HighlightTitles highlightTitles, CurrentSeason currentSeason, JsonMapper json,
                         @Value("${korleaguer.videos.enabled:true}") boolean videos) {
        this.players = players;
        this.appearances = appearances;
        this.details = details;
        this.gameLines = gameLines;
        this.highlightTitles = highlightTitles;
        this.currentSeason = currentSeason;
        this.json = json;
        this.videos = videos;
    }

    @Cacheable(cacheNames = ResponseCaches.VIDEOS_CACHE, key = "'all'")
    public VideosResponse find() {
        int season = currentSeason.current();
        if (!videos) {
            return new VideosResponse(season, List.of());
        }
        List<Long> playerIds = players.findAll().stream().map(Player::getId).toList();
        Map<PlayerGame, Appearance> played = new HashMap<>();
        for (Appearance appearance : appearances.findSeason(playerIds, season, SEASON_TYPES)) {
            played.put(new PlayerGame(appearance.getPlayer().getId(), appearance.getGame().getGamePk()), appearance);
        }
        if (played.isEmpty()) {
            return new VideosResponse(season, List.of());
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
        return new VideosResponse(season, withKoreanTitles(order(found)));
    }

    /** 최신 경기부터, 같은 경기는 선수 번호 순. 한 선수 한 경기 안에서는 저장된 순서(MLB에 올라온 순서) 그대로 펼친다 */
    static List<VideosResponse.Video> order(List<Found> found) {
        return found.stream()
                .sorted(Comparator.comparing((Found f) -> f.line().startTimeKst()).reversed()
                        .thenComparingLong(f -> f.line().playerId()))
                .flatMap(f -> f.highlights().stream().map(h -> new VideosResponse.Video(f.line(), h)))
                .toList();
    }

    /** 한국어 제목을 붙인다. 번역 표를 한 번만 묻는다. 제목이 빈 영상은 그대로 둔다(번역 표는 빈 제목을 묻지 않는다) */
    private List<VideosResponse.Video> withKoreanTitles(List<VideosResponse.Video> videos) {
        Map<String, String> korean = highlightTitles.koreanOf(
                videos.stream().map(v -> v.highlight().title()).toList());
        return videos.stream()
                .map(v -> v.highlight().title() == null ? v
                        : new VideosResponse.Video(v.game(), v.highlight().withTitleKo(korean.get(v.highlight().title()))))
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
