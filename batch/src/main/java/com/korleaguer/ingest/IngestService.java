package com.korleaguer.ingest;

import com.korleaguer.client.MlbBlockedException;
import com.korleaguer.client.MlbClient;
import com.korleaguer.config.CurrentSeason;
import com.korleaguer.config.ResponseCaches;
import com.korleaguer.config.RosterProperties;
import com.korleaguer.domain.IngestKind;
import com.korleaguer.domain.IngestLog;
import com.korleaguer.domain.IngestLogRepository;
import com.korleaguer.domain.IngestStatus;
import com.korleaguer.domain.Player;
import com.korleaguer.domain.PlayerRepository;
import com.korleaguer.domain.PlayerSeasonRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * 수집 진입점. MLB 공식 Stats API는 여기(수집기)서만 부르고, 화면용 API는 DB만 읽는다(경기 상세·리그 평균·하이라이트 제목 번역도 수집이 미리 받는다).
 * - 실행마다 ingest_log에 한 줄을 남긴다(requestsUsed = MLB 요청 수). 끝나면 응답에 나오는 데이터를 실제로 바꿨을 때만
 *   홈·선수·내 선수 응답 캐시를 비운다(ResponseCaches. 같은 내용을 다시 받았으면 그대로 둔다).
 *   스케줄 실행(SCHEDULED)이 MLB를 한 번도 부르지 않았고 하이라이트 제목도 옮기지 않았으면 줄을 남기지 않는다.
 * - 한 번에 하나만 돈다(IngestLock). 이미 도는 중이면 IngestAlreadyRunningException을 던진다.
 * - 단계마다 받은 것을 저장한다. MLB가 403/429로 거절하면 그 실행의 남은 단계는 건너뛰고 BLOCKED로 끝난다.
 * - mlb와 sample이 같은 코드를 탄다(MlbClient 구현만 다르다).
 * - 시즌은 단계가 돌 때 CurrentSeason에 묻는다(개막일이 지나면 다시 띄우지 않아도 새 시즌을 받는다).
 */
@Service
public class IngestService {

    private static final Logger log = LoggerFactory.getLogger(IngestService.class);
    /** 이 앞뒤 기간에 우리 팀 경기가 있으면 시즌 중으로 본다. */
    private static final int SEASON_MARGIN_DAYS = 3;
    /** 따라잡기 한 번에 선발·교체를 채우는 지난 경기 수(1초에 1회라 약 20초) */
    private static final int LINEUP_GAMES_PER_RUN = 20;
    /** 따라잡기 한 번에 경기 상세(타석별 기록·하이라이트)를 채우는 지난 경기 수(경기당 요청 1~2번이라 많아야 20번, 약 20초) */
    static final int DETAIL_GAMES_PER_RUN = 10;
    /**
     * 따라잡기 한 번에 하이라이트 제목을 옮기려고 AI를 부르는 횟수. 제목 하나에 1~2초라 보통 20초 안쪽이다
     * (선발·교체 채우기, 경기 상세 채우기와 같은 크기). 그동안 수집 잠금을 잡고 뒤 단계가 기다린다.
     * 12분마다 10개면 한 시간에 50개, 하루 1,200개까지 옮긴다
     */
    static final int TITLES_PER_RUN = 10;

    private final MlbClient client;
    private final PlayerWriter writer;
    private final PlayerRefresher playerRefresher;
    private final SeasonDatesRefresher seasonDatesRefresher;
    private final SeasonMetricRefresher seasonMetricRefresher;
    private final LeaguePositionRefresher leaguePositionRefresher;
    private final KoreanRecordsRefresher koreanRecordsRefresher;
    private final LeagueAverageRefresher leagueAverageRefresher;
    private final GameIngest gameIngest;
    private final GameDetailIngest gameDetailIngest;
    private final HighlightTitleIngest highlightTitleIngest;
    private final SharedYearByYear yearByYear;
    private final PlayerRepository players;
    private final PlayerSeasonRepository seasons;
    private final IngestLogRepository ingestLogs;
    private final RosterProperties roster;
    private final CurrentSeason currentSeason;
    private final ResponseCaches responseCaches;
    private final Clock clock;
    private final IngestLock ingestLock;

    public IngestService(MlbClient client, PlayerWriter writer, PlayerRefresher playerRefresher,
                         SeasonDatesRefresher seasonDatesRefresher, SeasonMetricRefresher seasonMetricRefresher,
                         LeaguePositionRefresher leaguePositionRefresher, KoreanRecordsRefresher koreanRecordsRefresher,
                         LeagueAverageRefresher leagueAverageRefresher, GameIngest gameIngest,
                         GameDetailIngest gameDetailIngest, HighlightTitleIngest highlightTitleIngest,
                         SharedYearByYear yearByYear, PlayerRepository players, PlayerSeasonRepository seasons,
                         IngestLogRepository ingestLogs, RosterProperties roster, CurrentSeason currentSeason,
                         ResponseCaches responseCaches, Clock clock, IngestLock ingestLock) {
        this.client = client;
        this.writer = writer;
        this.playerRefresher = playerRefresher;
        this.seasonDatesRefresher = seasonDatesRefresher;
        this.seasonMetricRefresher = seasonMetricRefresher;
        this.leaguePositionRefresher = leaguePositionRefresher;
        this.koreanRecordsRefresher = koreanRecordsRefresher;
        this.leagueAverageRefresher = leagueAverageRefresher;
        this.gameIngest = gameIngest;
        this.gameDetailIngest = gameDetailIngest;
        this.highlightTitleIngest = highlightTitleIngest;
        this.yearByYear = yearByYear;
        this.players = players;
        this.seasons = seasons;
        this.ingestLogs = ingestLogs;
        this.roster = roster;
        this.currentSeason = currentSeason;
        this.responseCaches = responseCaches;
        this.clock = clock;
        this.ingestLock = ingestLock;
    }

    /** 명단 선수를 만들고, 프로필·지금 팀·단계·이동 기록을 오늘 이미 받았어도 다시 받는다. */
    public IngestLog syncPlayers() {
        return run(IngestKind.PLAYERS, steps -> {
            ensureRoster();
            steps.add(() -> playersStep(true));
        });
    }

    /** 명단 선수 전원의 한 시즌을 (받은 적이 있어도) 다시 받는다. */
    public IngestLog ingestSeason(int season) {
        return run(IngestKind.SEASON, steps -> {
            ensureRoster();
            steps.add(() -> playersStep(false));
            steps.add(() -> gameIngest.backfillSeason(players.findByMlbIdIsNotNull(), season));
        });
    }

    /** 미국 날짜 usDate와 그 전날의 우리 팀 경기를 다시 받는다(끝난 경기도 박스스코어를 다시 받는다). */
    public IngestLog ingestGames(LocalDate usDate) {
        return run(IngestKind.GAMES, steps -> steps.add(() -> gameIngest.refreshGames(usDate.minusDays(1), usDate, true)));
    }

    /**
     * 따라잡기(스케줄과 앱 시작 때). 필요한 것만 받는다.
     * <ol>
     *   <li>명단 선수 줄 만들기</li>
     *   <li>오늘 아직 안 받은 시즌 날짜(올해·내년, 하루 한 번. 지금 시즌을 정할 때 쓴다)</li>
     *   <li>오늘 아직 안 받은 선수의 정보·이동 기록</li>
     *   <li>이번 시즌을 아직 안 받은 선수의 시즌 백필(개막일이 지나 시즌이 바뀌면 새 시즌을 받는다)</li>
     *   <li>refreshGames면: 우리 팀의 오늘·어제(미국 날짜) 경기 갱신(갱신이 밀렸으면 밀린 날부터), 끝난 경기 재확인</li>
     *   <li>선발·교체를 모르는 지난 경기를 최근 것부터 조금씩(LINEUP_GAMES_PER_RUN) 채우기</li>
     *   <li>경기 상세가 없거나 굳힐 때가 된 끝난 경기(메이저·마이너)를 최근 것부터 조금씩(DETAIL_GAMES_PER_RUN) 받기</li>
     *   <li>저장된 경기 상세의 하이라이트 영어 제목 가운데 한국어 번역이 없거나 번역 규칙 판이 낡은 것을 조금씩(TITLES_PER_RUN) 옮기기
     *       (HighlightTitleIngest. MLB가 아니라 AI를 부른다. 실패해도 수집을 멈추지 않는다)</li>
     *   <li>오늘 아직 안 받은 선수의 MLB 안 위치·시즌별 기록(하루 한 번, LeaguePositionRefresher. lookAhead 단계보다도 뒤)</li>
     *   <li>한국인 메이저리거 역대 기록의 시즌별 개수 기록(명단 선수는 하루 한 번, 명단 밖 선수는 처음 한 번, KoreanRecordsRefresher)</li>
     *   <li>리그 평균(화면의 wRC+·ERA+ 기준): 아직 없는 (시즌, 단계)는 받고, 지금 시즌 줄은 시즌 중일 때만 하루 한 번 다시 받는다
     *       (LeagueAverageRefresher. 앞 단계가 받은 경기 기록으로 받을 조합을 정하므로 맨 뒤)</li>
     * </ol>
     */
    public IngestLog catchUp(boolean refreshGames) {
        return catchUp(refreshGames, false);
    }

    /**
     * 따라잡기에 lookAhead면 앞 일정 보기(하루 한 번 앞으로 7일 일정)를 더한다.
     * 스케줄이 비시즌일 때 이것으로 포스트시즌처럼 새로 잡힌 경기를 보고 시즌 중으로 돌아온다.
     * 비시즌에는 시즌 성적표에 쓸 시즌 합계·고급 지표도 받는다(정규시즌이 끝난 뒤 하루 한 번, SeasonMetricRefresher).
     */
    public IngestLog catchUp(boolean refreshGames, boolean lookAhead) {
        return run(IngestKind.SCHEDULED, steps -> {
            ensureRoster();
            steps.add(seasonDatesRefresher::refresh);
            steps.add(() -> playersStep(false));
            steps.add(() -> {
                int season = currentSeason.current();
                return gameIngest.backfillSeason(withoutSeason(players.findByMlbIdIsNotNull(), season), season);
            });
            if (refreshGames) {
                steps.add(gameIngest::refreshRecent);
                steps.add(gameIngest::recheckFinals);
            }
            steps.add(() -> gameIngest.fillLineups(LINEUP_GAMES_PER_RUN));
            steps.add(() -> gameDetailIngest.fill(DETAIL_GAMES_PER_RUN));
            steps.add(() -> highlightTitleIngest.translate(TITLES_PER_RUN));
            if (lookAhead) {
                steps.add(gameIngest::lookAhead);
                steps.add(seasonMetricRefresher::refresh);
            }
            // 맨 뒤: 이 단계가 실패해도 앞 일정 보기(시즌 복귀)·성적표 수집이 그 실행에서 빠지지 않는다
            steps.add(leaguePositionRefresher::refresh);
            steps.add(koreanRecordsRefresher::refresh);
            steps.add(() -> leagueAverageRefresher.refresh(inSeason(clock.instant())));
        });
    }

    /**
     * 이번 시즌 경기가 지금 앞뒤 며칠 안에 있는지(DB만 본다). 없으면 비시즌으로 보고 경기 갱신을 하지 않고,
     * 스케줄이 하루 한 번 앞 일정만 받는다(catchUp의 lookAhead).
     */
    public boolean inSeason(Instant now) {
        return gameIngest.hasGamesAround(now, SEASON_MARGIN_DAYS);
    }

    private void ensureRoster() {
        for (RosterProperties.Entry entry : roster.baseball()) {
            writer.ensurePlayer(entry.nameKo(), entry.mlbId());
        }
    }

    private String playersStep(boolean force) {
        PlayerRefresher.Result result = playerRefresher.refresh(force);
        if (result.blocked()) {
            throw new MlbBlockedException(result.describe(), null);
        }
        return result.describe();
    }

    private List<Player> withoutSeason(List<Player> candidates, int season) {
        return candidates.stream().filter(p -> !seasons.exists(p.getId(), season)).toList();
    }

    /**
     * 수집 한 번. plan이 단계(Supplier: 남길 메시지)를 차례로 넣고, 여기서 하나씩 돌린다.
     * 403/429가 나면 남은 단계는 건너뛴다. 그 밖의 예외는 FAILED로 남긴다.
     * 단계들이 함께 쓴 선수 시즌별 기록(SharedYearByYear)은 끝날 때 버린다.
     */
    private IngestLog run(IngestKind kind, Consumer<List<Supplier<String>>> plan) {
        ingestLock.acquire();
        try {
            IngestLog entry = ingestLogs.save(IngestLog.start(kind, clock.instant()));
            long requestsBefore = client.requestCount();
            long titlesBefore = highlightTitleIngest.translatedCount();
            List<String> messages = new ArrayList<>();
            IngestStatus status = IngestStatus.SUCCESS;
            try {
                List<Supplier<String>> steps = new ArrayList<>();
                plan.accept(steps);
                for (Supplier<String> step : steps) {
                    String message = step.get();
                    if (message != null && !message.isEmpty()) {
                        messages.add(message);
                    }
                }
            } catch (MlbBlockedException e) {
                log.warn("ingest {} stopped: MLB refused ({})", kind, e.getMessage());
                status = IngestStatus.BLOCKED;
                messages.add("MLB가 요청을 거절해(403/429) 중단: " + e.getMessage());
            } catch (RuntimeException e) {
                log.error("ingest {} failed", kind, e);
                status = IngestStatus.FAILED;
                messages.add(e.getClass().getSimpleName() + ": " + e.getMessage());
            }
            int requestsUsed = (int) (client.requestCount() - requestsBefore);
            String message = messages.isEmpty() ? "할 일 없음" : String.join(" · ", messages);
            entry.finish(status, message, requestsUsed, clock.instant());
            log.info("ingest {} {} ({} MLB requests): {}", kind, status, requestsUsed, message);
            boolean titlesTranslated = highlightTitleIngest.translatedCount() != titlesBefore;
            if (kind == IngestKind.SCHEDULED && status == IngestStatus.SUCCESS && requestsUsed == 0
                    && !titlesTranslated) {
                // 할 일이 없던 스케줄 실행은 남기지 않는다(12분마다 쌓이지 않게). 하이라이트 제목만 옮긴 실행은 남긴다(MLB 요청 0번).
                ingestLogs.delete(entry);
                return entry;
            }
            return ingestLogs.save(entry);
        } finally {
            try {
                // 잠금을 쥔 채 버린다. 먼저 풀면 다음 수집이 채운 기록까지 지울 수 있다.
                yearByYear.clear();
            } finally {
                // 버리기가 예외를 던져도 잠금은 푼다. 안 풀면 그 뒤 수집이 모두 막힌다.
                ingestLock.release();
                // 이번 수집이 응답에 나오는 데이터를 바꿨으면 캐시를 비운다. 잠금을 푼 뒤에 해서 다음 수집을 붙잡지 않는다.
                responseCaches.clearIfDataChanged("수집 " + kind);
            }
        }
    }
}
