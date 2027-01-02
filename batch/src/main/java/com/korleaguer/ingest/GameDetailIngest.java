package com.korleaguer.ingest;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.korleaguer.client.MlbApiException;
import com.korleaguer.client.MlbBlockedException;
import com.korleaguer.client.MlbClient;
import com.korleaguer.client.MlbGameContent;
import com.korleaguer.client.MlbPlayByPlay;
import com.korleaguer.domain.Appearance;
import com.korleaguer.domain.AppearanceRepository;
import com.korleaguer.domain.Game;
import com.korleaguer.domain.GameDetail;
import com.korleaguer.domain.MinorGameLog;
import com.korleaguer.domain.MinorGameLogRepository;
import com.korleaguer.domain.MlbAsk;
import com.korleaguer.domain.MlbAskRepository;
import com.korleaguer.domain.Player;
import com.korleaguer.domain.PlayerGameDetail;
import com.korleaguer.domain.PlayerGameDetailRepository;
import com.korleaguer.domain.PlayerGameKey;
import com.korleaguer.domain.PlayerRepository;
import com.korleaguer.domain.PlayerGameTrack;
import com.korleaguer.domain.PlayerGameTrackRepository;
import com.korleaguer.domain.Role;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 경기 상세(선수 한 명 · 경기 한 개의 타석별 기록·하이라이트)를 MLB에서 받아 player_game_detail에 둔다(이슈 #229).
 * 화면용 API(GameDetailService)는 여기서 저장한 것만 읽는다.
 * <ul>
 *   <li>받는 대상: 우리 선수가 뛴 경기. 메이저는 기록(appearance)이 있는 (선수, 경기), 마이너는 minor_game_log 줄이 있는 (선수, 경기).</li>
 *   <li>MLB 요청은 경기당 한 번씩: playByPlay 1번, 끝난 메이저 경기면 content(영상 목록) 1번 더. 마이너 경기에는 MLB 하이라이트가 없어 묻지 않는다.
 *       진행 중 경기는 수집 때마다 받으므로 playByPlay만 받고(요청을 아낀다), 하이라이트는 끝난 뒤에 받는다.
 *       같은 경기에 우리 선수가 둘이면 한 번 받은 것으로 둘 다 만든다.</li>
 *   <li>MLB에 타석별 기록이 없거나(404) 저장 칸보다 긴 경기는, 굳힐 때가 됐으면 '없음'(available=false)으로 굳힌다.
 *       그러지 않으면 그 경기가 채우기 줄 맨 앞에 남아 실행마다 다시 묻고 뒤 경기를 막는다.</li>
 *   <li>굳힘(complete): 끝난 경기를 시작 COMPLETE_AFTER(하루) 뒤에 받았으면 굳힌다(하이라이트가 다 올라온 뒤).
 *       시작 시각을 모르는 끝난 경기는 기다릴 기준이 없어 바로 굳힌다. 굳은 것은 다시 받지 않는다.</li>
 *   <li>받는 때: (1) 박스스코어를 받는 메이저 경기에서 같이(refresh. 진행 중 경기는 수집 때마다 갱신된다),
 *       (2) 빠졌거나 굳힐 때가 된 것을 최근 경기부터 조금씩(fill).</li>
 *   <li>상세를 저장하면 그 하이라이트 제목을 번역 대기 줄에 넣는다(HighlightTitleIngest.offer. 번역은 그 단계가 한다).</li>
 *   <li>상세를 저장할 때 같은 타석별 기록에서 타석마다 들어온 공 기록(PlayTrack)도 만들어 player_game_track에 둔다(이슈 #598).
 *       MLB 요청은 늘지 않는다. 상세와 따로 두는 까닭은 PlayerGameTrack 설명에 있다.</li>
 *   <li>공 기록을 저장하기 전에 받아 굳은 상세는 다시 받지 않아 공 기록이 없다. 그런 지난 경기는 타석별 기록만 다시 받아
 *       공 기록 줄을 채운다(fillTracks, 이슈 #601). 다 채우면 이 단계는 MLB를 부르지 않는다.</li>
 *   <li>같은 영상 목록(content)에 있는 경기 전체 하이라이트도 경기마다 한 줄로 저장한다(GameRecapIngest, 이슈 #629). MLB 요청은 늘지 않는다.</li>
 * </ul>
 * 403/429(MlbBlockedException)는 그대로 던져 그 실행을 멈추게 한다. 다른 오류는 그 경기만 건너뛴다.
 * 채우기에서 실패한 경기는 '받아 봤음'(굳지 않은 available=false)을 남기고 RETRY_AFTER 뒤에 다시 받는다.
 * 그러지 않으면 계속 실패하는 경기가 채우기 줄 맨 앞에 남아 실행마다 다시 묻고, 상한만큼 쌓이면 뒤 경기를 막는다.
 */
@Component
public class GameDetailIngest {

    /** 끝난 경기는 시작 뒤 이만큼 지나 받았으면 굳힌다(하이라이트가 다 올라온 뒤) */
    static final Duration COMPLETE_AFTER = Duration.ofDays(1);
    /** 채우기가 굳지 않은 상세(받다 실패한 경기 포함)를 다시 받기까지. 계속 실패하는 경기를 실행마다 다시 묻지 않게 한다 */
    static final Duration RETRY_AFTER = Duration.ofHours(6);

    private static final Logger log = LoggerFactory.getLogger(GameDetailIngest.class);

    private final MlbClient client;
    private final AppearanceRepository appearances;
    private final MinorGameLogRepository minorGames;
    private final PlayerGameDetailRepository details;
    private final PlayerGameTrackRepository tracks;
    private final PlayerRepository players;
    private final MlbAskRepository asks;
    private final HighlightTitleIngest highlightTitles;
    private final GameRecapIngest recaps;
    private final JsonMapper json;
    /**
     * 상세를 저장할 때 쓰는 JSON 쓰기. 타석의 공 기록(track)은 공 기록 표에 따로 두므로 상세 JSON에는 그 자리도 쓰지 않는다.
     * 빈 자리("track":null)만으로도 타석마다 13자라, 타자를 많이 상대한 투수 경기에서 상세 한 줄의 길이 한도를 앞당긴다
     */
    private final JsonMapper detailJson;
    private final Clock clock;

    public GameDetailIngest(MlbClient client, AppearanceRepository appearances, MinorGameLogRepository minorGames,
                            PlayerGameDetailRepository details, PlayerGameTrackRepository tracks,
                            PlayerRepository players, MlbAskRepository asks,
                            HighlightTitleIngest highlightTitles, GameRecapIngest recaps, JsonMapper json, Clock clock) {
        this.client = client;
        this.appearances = appearances;
        this.minorGames = minorGames;
        this.details = details;
        this.tracks = tracks;
        this.players = players;
        this.asks = asks;
        this.highlightTitles = highlightTitles;
        this.recaps = recaps;
        this.json = json;
        this.detailJson = json.rebuild().addMixIn(GameDetail.GamePlay.class, StoredPlay.class).build();
        this.clock = clock;
    }

    /**
     * 박스스코어를 방금 받은 메이저 경기의 상세를 받는다(진행 중·방금 끝남·재확인). 그 경기에 기록이 있는 우리 선수 중
     * 상세가 아직 굳지 않은 선수만 만든다. 받을 선수가 없으면 MLB를 부르지 않는다.
     *
     * @return 저장한 상세 수(선수 수)
     * @throws MlbBlockedException 403/429
     * @throws MlbApiException     그 밖의 MLB 오류(부르는 쪽이 이 경기만 건너뛴다)
     */
    public int refresh(Game game, Instant now) {
        List<Player> targets = appearances.findWithPlayerByGame(game.getGamePk()).stream()
                .map(Appearance::getPlayer)
                .filter(p -> p.getMlbId() != null)
                .filter(p -> notComplete(p, game.getGamePk()))
                .toList();
        if (targets.isEmpty()) {
            return 0;
        }
        return fetch(game.getGamePk(), true, game.isFinal(), game.getStartTimeUtc(), targets, now);
    }

    /**
     * 끝난 경기 중 상세가 없거나, 아직 굳지 않았는데 굳힐 때가 된 (선수, 경기)를 최근 경기부터 limit경기까지 받는다(메이저·마이너 모두).
     * 경기 하나가 요청 1~2번이므로 한 번 실행에 MLB 요청은 많아야 limit × 2번이다. 실패한 경기도 limit에 센다.
     */
    public String fill(int limit) {
        Instant now = clock.instant();
        int asked = 0;
        int games = 0;
        int saved = 0;
        for (Pending game : pending()) {
            List<Player> targets = game.players().stream()
                    .filter(p -> missingOrDue(p, game.gamePk(), game.start(), now))
                    .toList();
            if (targets.isEmpty()) {
                continue;
            }
            if (asked == limit) {
                break;
            }
            asked++;
            try {
                int fetched = fetch(game.gamePk(), game.major(), true, game.start(), targets, now);
                if (fetched > 0) {
                    games++;
                    saved += fetched;
                }
            } catch (MlbBlockedException e) {
                throw e;
            } catch (MlbApiException e) {
                log.warn("[mlb] game detail {} failed, will retry in {} ({})", game.gamePk(), RETRY_AFTER,
                        e.getMessage());
                targets.forEach(p -> markTried(p, game.gamePk(), now));
            } catch (RuntimeException e) {
                if (Thread.currentThread().isInterrupted()) {
                    // 서버가 내려가며 끊긴 것이다. 이 경기의 잘못이 아니라 적지 않고 올린다(fillTracks와 같다)
                    throw e;
                }
                // 응답을 읽거나 상세를 만들다 난 예상 못 한 오류. 던지면 따라잡기의 뒤 단계가 돌지 않고,
                // 이 경기가 실행마다 맨 앞에 다시 잡혀 계속 막는다. 이 경기만 건너뛴다
                log.error("[mlb] game detail {} could not be built, will retry in {}", game.gamePk(), RETRY_AFTER, e);
                targets.forEach(p -> markTried(p, game.gamePk(), now));
            }
        }
        return saved == 0 ? "" : "경기 상세 " + saved + "개(경기 " + games + "개)";
    }

    /**
     * 굳은 상세는 있는데 공 기록 줄이 없는 (선수, 경기)를 경기 번호가 큰 것(대체로 최근 경기)부터 limit경기까지 채운다(이슈 #601).
     * 타석별 기록만 다시 받아(경기당 요청 1번. 영상 목록은 묻지 않는다) 공 기록 줄만 만들고, 저장된 상세는 건드리지 않는다.
     * 같은 경기에 우리 선수가 둘이면 한 번 받은 것으로 둘 다 만든다. 다 채우면 MLB를 부르지 않는다.
     * MLB에 타석별 기록이 없는 경기(404)는 빈 줄을 남겨 다시 묻지 않는다. 받다 실패했거나 받은 기록으로 공 기록을 만들지 못한 경기는
     * RETRY_AFTER가 지날 때까지 건너뛰고(그러지 않으면 그 경기가 맨 앞에 남아 실행마다 다시 묻거나 따라잡기를 막는다),
     * 그런 경기도 limit에 센다.
     *
     * @throws MlbBlockedException 403/429
     */
    public String fillTracks(int limit) {
        Instant now = clock.instant();
        Set<String> failed = Set.copyOf(asks.findKeysAskedSince(MlbAsk.Subject.GAME_TRACK_FAILED, now.minus(RETRY_AFTER)));
        Map<Long, List<Long>> playersByGame = new LinkedHashMap<>();
        for (PlayerGameKey key : details.findCompleteWithoutTrack()) {
            if (!failed.contains(String.valueOf(key.gamePk()))) {
                playersByGame.computeIfAbsent(key.gamePk(), pk -> new ArrayList<>()).add(key.playerId());
            }
        }
        if (playersByGame.isEmpty()) {
            return "";
        }
        Map<Long, Player> byId = players.findByMlbIdIsNotNull().stream()
                .collect(Collectors.toMap(Player::getId, Function.identity()));
        int asked = 0;
        int games = 0;
        int saved = 0;
        for (Map.Entry<Long, List<Long>> game : playersByGame.entrySet()) {
            long gamePk = game.getKey();
            List<Player> targets = game.getValue().stream().map(byId::get).filter(Objects::nonNull).toList();
            if (targets.isEmpty()) {
                continue;
            }
            if (asked == limit) {
                break;
            }
            asked++;
            try {
                MlbPlayByPlay pbp = client.getPlayByPlay(gamePk);
                for (Player player : targets) {
                    if (pbp == null) {
                        storeNoTracks(player.getId(), gamePk, now);
                    } else {
                        storeTracks(player, gamePk, pbp, now);
                    }
                }
                games++;
                saved += targets.size();
            } catch (MlbBlockedException e) {
                throw e;
            } catch (MlbApiException e) {
                log.warn("[mlb] game track {} failed, will retry in {} ({})", gamePk, RETRY_AFTER, e.getMessage());
                asks.markAsked(MlbAsk.Subject.GAME_TRACK_FAILED, String.valueOf(gamePk), now);
            } catch (RuntimeException e) {
                if (Thread.currentThread().isInterrupted()) {
                    // 서버가 내려가며 끊긴 것이다(요청 간격을 기다리던 RateLimiter가 인터럽트 표시를 다시 세우고 던진다).
                    // 이 경기의 잘못이 아니라 적지 않고 올린다. 적으면 남은 경기마다 같은 예외가 나 한도만큼 6시간 건너뛴다
                    throw e;
                }
                // 응답을 읽거나 공 기록을 만들다 난 예상 못 한 오류. 여러 해 전 경기까지 처음 읽는 단계라 그런 경기가 있을 수 있다.
                // 던지면 따라잡기의 뒤 단계가 돌지 않고, 이 경기가 실행마다 맨 앞에 다시 잡혀 계속 막는다. 이 경기만 건너뛴다
                log.error("[mlb] game track {} could not be built, will retry in {}", gamePk, RETRY_AFTER, e);
                asks.markAsked(MlbAsk.Subject.GAME_TRACK_FAILED, String.valueOf(gamePk), now);
            }
        }
        return saved == 0 ? "" : "지난 경기 공 기록 " + saved + "개(경기 " + games + "개)";
    }

    // 굳은 상세가 없는 끝난 경기와 그 경기의 우리 선수들, 최근 경기부터(시작 시각을 모르는 경기는 맨 뒤)
    private List<Pending> pending() {
        Map<Long, Pending> byGame = new LinkedHashMap<>();
        for (Appearance a : appearances.findFinalsWithoutCompleteDetail()) {
            Game game = a.getGame();
            byGame.computeIfAbsent(game.getGamePk(),
                    pk -> new Pending(pk, true, game.getStartTimeUtc(), new ArrayList<>())).players().add(a.getPlayer());
        }
        for (MinorGameLog minor : minorGames.findWithoutCompleteDetail()) {
            // 같은 번호가 메이저 일정에 있으면 메이저 경기로 본다(한 경기를 두 번 받지 않게)
            Pending game = byGame.computeIfAbsent(minor.getGamePk(),
                    pk -> new Pending(pk, false, minorStart(minor), new ArrayList<>()));
            if (!game.major()) {
                game.players().add(minor.getPlayer());
            }
        }
        return byGame.values().stream()
                .sorted(Comparator.comparing(Pending::start, Comparator.nullsLast(Comparator.reverseOrder())))
                .toList();
    }

    // 마이너 기록은 끝난 경기만 온다. 시작 시각을 모르면 공식 날짜(미국) 하루 끝으로 본다
    private static Instant minorStart(MinorGameLog minor) {
        return minor.getSchedule() != null && minor.getSchedule().startTimeUtc() != null
                ? minor.getSchedule().startTimeUtc()
                : minor.getGameDate().atTime(LocalTime.MAX).toInstant(ZoneOffset.UTC);
    }

    // 박스스코어를 받을 때: 굳지 않았으면 매번 갱신한다(진행 중 경기의 새 타석, 방금 끝난 경기의 늦게 올라온 하이라이트)
    private boolean notComplete(Player player, long gamePk) {
        return details.findByPlayerIdAndGamePk(player.getId(), gamePk).map(d -> !d.isComplete()).orElse(true);
    }

    // 뒤에서 채울 때: 상세가 없거나, 굳지 않았는데 지금 받으면 굳는 경기만. 굳기 전 상세를 실행마다 다시 받지 않는다
    private boolean missingOrDue(Player player, long gamePk, Instant start, Instant now) {
        Optional<PlayerGameDetail> saved = details.findByPlayerIdAndGamePk(player.getId(), gamePk);
        return saved.isEmpty() || (!saved.get().isComplete() && completesAt(start, now)
                && !now.isBefore(saved.get().getFetchedAt().plus(RETRY_AFTER)));
    }

    // 받다 실패한 경기에 '받아 봤음'을 남긴다: 굳지 않은 상세가 있으면 받은 시각만 지금으로, 없으면 굳지 않은 '없음'을 넣는다.
    // 이미 굳은 상세는 그대로 둔다. 상세는 선수마다 따로 저장해 앞 선수는 굳었을 수 있고, 다른 실행이 그사이 굳혔을 수도 있다
    // ('받아 봤음'으로 덮으면 굳지 않은 것으로 되돌아가 6시간마다 다시 받는다)
    private void markTried(Player player, long gamePk, Instant now) {
        Optional<PlayerGameDetail> saved = details.findByPlayerIdAndGamePk(player.getId(), gamePk);
        if (saved.isPresent()) {
            if (!saved.get().isComplete()) {
                saved.get().update(saved.get().getPayload(), false, now);
                details.save(saved.get());
            }
            return;
        }
        // 다시 찾지 않고 바로 넣는다. 찾아서 덮으면 그사이 다른 실행이 넣은 상세를 '없음'으로 바꾼다
        PlayerGameDetail row = new PlayerGameDetail(player.getId(), gamePk);
        row.update(detailJson.writeValueAsString(GameDetail.unavailable(player.getId(), gamePk, player.role().name())),
                false, now);
        try {
            details.save(row);
        } catch (DataIntegrityViolationException e) {
            // 배포 중 겹쳐 뜬 다른 서버가 같은 선수·경기의 상세를 방금 넣었다. 그쪽이 받은 것을 그대로 둔다.
            // 바깥 트랜잭션이 없어야 잡고 끝난다(DuplicateKeyOutsideTransactionTest)
            log.debug("game detail {} for player {} saved by another server", gamePk, player.getId());
        }
    }

    private int fetch(long gamePk, boolean major, boolean isFinal, Instant start, List<Player> targets, Instant now) {
        MlbPlayByPlay pbp = client.getPlayByPlay(gamePk);
        boolean complete = isFinal && completesAt(start, now);
        if (pbp == null) {
            if (complete) {
                // 빈 공 기록 줄도 함께 남긴다. 줄이 없으면 지난 경기 공 기록 채우기(fillTracks)가 이 경기를 한 번 더 묻는다
                targets.forEach(p -> {
                    storeNoTracks(p.getId(), gamePk, now);
                    store(GameDetail.unavailable(p.getId(), gamePk, p.role().name()), true, now);
                });
            }
            return 0;
        }
        // 진행 중에는 영상 목록을 묻지 않는다(수집 때마다 받으므로 경기당 요청이 두 배가 된다. 하이라이트는 끝난 뒤에 받는다)
        MlbGameContent content = major && isFinal ? client.getGameContent(gamePk) : null;
        if (content != null) {
            recaps.keep(gamePk, content, complete, now);
        }
        int saved = 0;
        for (Player player : targets) {
            Role role = player.role();
            GameDetail detail = new GameDetail(player.getId(), gamePk, role.name(), true, major,
                    GameDetails.plays(pbp, player.getMlbId(), role), GameDetails.highlights(content, player.getMlbId()));
            // 공 기록을 상세보다 먼저 둔다. 굳은 상세는 다시 받지 않아서, 상세만 저장되고 공 기록 저장이 실패하면 그 경기는
            // 공 기록 없이 남는다. 이 순서면 공 기록 저장이 실패할 때 상세도 저장되지 않아 다음 수집이 다시 받는다
            storeTracks(player, gamePk, pbp, now);
            if (save(detail, player, complete, now)) {
                saved++;
            }
        }
        return saved;
    }

    // 상세를 만드는 그 타석별 기록에서 공 기록도 만들어 둔다(진행 중 경기는 상세처럼 받을 때마다 덮어쓴다)
    private void storeTracks(Player player, long gamePk, MlbPlayByPlay pbp, Instant now) {
        PlayerGameTrack row = tracks.findByPlayerIdAndGamePk(player.getId(), gamePk)
                .orElseGet(() -> new PlayerGameTrack(player.getId(), gamePk));
        row.update(json.writeValueAsString(GameDetails.tracks(pbp, player.getMlbId(), player.role())), now);
        tracks.save(row);
    }

    // MLB에 타석별 기록이 없는 경기: 빈 줄을 둬서 다시 묻지 않는다
    private void storeNoTracks(long playerId, long gamePk, Instant now) {
        PlayerGameTrack row = tracks.findByPlayerIdAndGamePk(playerId, gamePk)
                .orElseGet(() -> new PlayerGameTrack(playerId, gamePk));
        row.update(PlayerGameTrack.NO_TRACKS, now);
        tracks.save(row);
    }

    private static boolean completesAt(Instant start, Instant now) {
        return start == null || !now.isBefore(start.plus(COMPLETE_AFTER));
    }

    private boolean save(GameDetail detail, Player player, boolean complete, Instant now) {
        Fitted fitted = fitted(detail);
        if (fitted == null) {
            log.warn("game detail {} for player {} is too long to keep", detail.gamePk(), detail.playerId());
            if (complete) {
                store(GameDetail.unavailable(detail.playerId(), detail.gamePk(), detail.role()), true, now);
            }
            return false;
        }
        store(detail.playerId(), detail.gamePk(), fitted.payload(), complete, now);
        // 저장한 하이라이트의 제목을 번역 대기 줄에 넣는다(칸에 못 들어가 덜어 낸 영상의 제목은 넣지 않는다)
        highlightTitles.offer(fitted.detail(), player);
        return true;
    }

    // '없음'처럼 짧은 상세를 그대로 저장한다
    private void store(GameDetail detail, boolean complete, Instant now) {
        store(detail.playerId(), detail.gamePk(), detailJson.writeValueAsString(detail), complete, now);
    }

    private void store(long playerId, long gamePk, String payload, boolean complete, Instant now) {
        PlayerGameDetail row = details.findByPlayerIdAndGamePk(playerId, gamePk)
                .orElseGet(() -> new PlayerGameDetail(playerId, gamePk));
        row.update(payload, complete, now);
        details.save(row);
    }

    /** 저장할 상세와 그 JSON. 칸보다 길면 뒤 하이라이트부터 덜어 낸다. 그래도 길면 null(저장하지 않음) */
    private Fitted fitted(GameDetail detail) {
        List<GameDetail.GameHighlight> highlights = new ArrayList<>(detail.highlights());
        while (true) {
            GameDetail candidate = new GameDetail(detail.playerId(), detail.gamePk(), detail.role(),
                    detail.available(), detail.clips(), detail.plays(), List.copyOf(highlights));
            String payload = detailJson.writeValueAsString(candidate);
            if (payload.length() <= PlayerGameDetail.MAX_PAYLOAD_LENGTH) {
                return new Fitted(candidate, payload);
            }
            if (highlights.isEmpty()) {
                return null;
            }
            highlights.removeLast();
        }
    }

    /** 칸에 맞춘 상세와 저장할 JSON */
    private record Fitted(GameDetail detail, String payload) {
    }

    /** 상세를 받을 끝난 경기 하나와 그 경기의 우리 선수들 */
    private record Pending(long gamePk, boolean major, Instant start, List<Player> players) {
    }

    /** 저장하는 상세 JSON에서 타석의 공 기록 자리를 빼는 표시(응답에는 그대로 나간다) */
    @JsonIgnoreProperties("track")
    private interface StoredPlay {
    }
}
