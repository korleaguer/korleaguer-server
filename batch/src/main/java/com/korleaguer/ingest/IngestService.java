package com.korleaguer.ingest;

import com.korleaguer.client.MlbBlockedException;
import com.korleaguer.config.CurrentSeason;
import com.korleaguer.config.RosterProperties;
import com.korleaguer.domain.IngestKind;
import com.korleaguer.domain.IngestLog;
import com.korleaguer.domain.Player;
import com.korleaguer.domain.PlayerRepository;
import com.korleaguer.domain.PlayerSeasonRepository;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

/**
 * 수집 진입점. MLB 공식 Stats API는 여기(수집기)서만 부르고, 화면용 API는 DB만 읽는다(경기 상세·리그 평균·하이라이트 제목 번역도 수집이 미리 받는다).
 * - 수집 종류마다 어떤 단계를 어떤 순서로 돌지 정한다. 돌리는 틀(잠금, ingest_log, 실패 처리, 끝날 때 정리와 캐시 비우기)은 IngestRunner다.
 * - 단계마다 받은 것을 저장한다. 한 단계가 예외를 던지면 그 실행의 남은 단계는 건너뛴다(MLB 403/429면 BLOCKED, 그 밖은 FAILED).
 * - mlb와 sample이 같은 코드를 탄다(MlbClient 구현만 다르다).
 * - 시즌은 단계가 돌 때 CurrentSeason에 묻는다(개막일이 지나면 다시 띄우지 않아도 새 시즌을 받는다).
 */
@Service
public class IngestService {

    /** 이 앞뒤 기간에 우리 팀 경기가 있으면 시즌 중으로 본다. */
    private static final int SEASON_MARGIN_DAYS = 3;
    /** 따라잡기 한 번에 선발·교체를 채우는 지난 경기 수(1초에 1회라 약 20초) */
    private static final int LINEUP_GAMES_PER_RUN = 20;
    /** 따라잡기 한 번에 경기 상세(타석별 기록·하이라이트)를 채우는 지난 경기 수(경기당 요청 1~2번이라 많아야 20번, 약 20초) */
    static final int DETAIL_GAMES_PER_RUN = 10;
    /**
     * 따라잡기 한 번에 공 기록을 채우는 지난 경기 수(경기당 요청 1번이라 20번, 약 20초. 경기 상세 채우기와 같은 요청 수).
     * 12분마다 20경기면 한 시간에 100경기라, 처음 채울 천 경기쯤이 반나절이면 끝난다. 다 채우면 이 단계는 MLB를 부르지 않는다
     */
    static final int TRACK_GAMES_PER_RUN = 20;
    /** 따라잡기 한 번에 경기 하이라이트를 채우는 지난 경기 수(경기당 요청 1번, 공 기록 채우기와 같은 수). 다 채우면 MLB를 부르지 않는다 */
    static final int RECAP_GAMES_PER_RUN = 20;
    /**
     * 따라잡기 한 번에 하이라이트 제목을 옮기려고 AI를 부르는 횟수. 제목 하나에 1~2초라 보통 20초 안쪽이다
     * (선발·교체 채우기, 경기 상세 채우기와 같은 크기). 그동안 수집 잠금을 잡고 뒤 단계가 기다린다.
     * 12분마다 10개면 한 시간에 50개, 하루 1,200개까지 옮긴다
     */
    static final int TITLES_PER_RUN = 10;

    private final PlayerWriter writer;
    private final PlayerRefresher playerRefresher;
    private final SeasonDatesRefresher seasonDatesRefresher;
    private final SeasonMetricRefresher seasonMetricRefresher;
    private final LeaguePositionRefresher leaguePositionRefresher;
    private final KoreanRecordsRefresher koreanRecordsRefresher;
    private final LeagueAverageRefresher leagueAverageRefresher;
    private final TeamSeasonRefresher teamSeasonRefresher;
    private final PastSeasonRefresher pastSeasonRefresher;
    private final GameIngest gameIngest;
    private final GameDetailIngest gameDetailIngest;
    private final GameRecapIngest gameRecapIngest;
    private final HighlightTitleIngest highlightTitleIngest;
    private final PlayerRepository players;
    private final PlayerSeasonRepository seasons;
    private final RosterProperties roster;
    private final CurrentSeason currentSeason;
    private final Clock clock;
    private final IngestRunner runner;

    public IngestService(PlayerWriter writer, PlayerRefresher playerRefresher,
                         SeasonDatesRefresher seasonDatesRefresher, SeasonMetricRefresher seasonMetricRefresher,
                         LeaguePositionRefresher leaguePositionRefresher, KoreanRecordsRefresher koreanRecordsRefresher,
                         LeagueAverageRefresher leagueAverageRefresher, TeamSeasonRefresher teamSeasonRefresher,
                         PastSeasonRefresher pastSeasonRefresher, GameIngest gameIngest,
                         GameDetailIngest gameDetailIngest, GameRecapIngest gameRecapIngest,
                         HighlightTitleIngest highlightTitleIngest,
                         PlayerRepository players, PlayerSeasonRepository seasons, RosterProperties roster,
                         CurrentSeason currentSeason, Clock clock, IngestRunner runner) {
        this.writer = writer;
        this.playerRefresher = playerRefresher;
        this.seasonDatesRefresher = seasonDatesRefresher;
        this.seasonMetricRefresher = seasonMetricRefresher;
        this.leaguePositionRefresher = leaguePositionRefresher;
        this.koreanRecordsRefresher = koreanRecordsRefresher;
        this.leagueAverageRefresher = leagueAverageRefresher;
        this.teamSeasonRefresher = teamSeasonRefresher;
        this.pastSeasonRefresher = pastSeasonRefresher;
        this.gameIngest = gameIngest;
        this.gameDetailIngest = gameDetailIngest;
        this.gameRecapIngest = gameRecapIngest;
        this.highlightTitleIngest = highlightTitleIngest;
        this.players = players;
        this.seasons = seasons;
        this.roster = roster;
        this.currentSeason = currentSeason;
        this.clock = clock;
        this.runner = runner;
    }

    /** 명단 선수를 만들고, 프로필·지금 팀·단계·이동 기록을 오늘 이미 받았어도 다시 받는다. */
    public IngestLog syncPlayers() {
        return runner.run(IngestKind.PLAYERS, steps -> {
            ensureRoster();
            steps.add(() -> playersStep(true));
        });
    }

    /** 명단 선수 전원의 한 시즌을 (받은 적이 있어도) 다시 받는다. */
    public IngestLog ingestSeason(int season) {
        return runner.run(IngestKind.SEASON, steps -> {
            ensureRoster();
            steps.add(() -> playersStep(false));
            steps.add(() -> gameIngest.backfillSeason(players.findByMlbIdIsNotNull(), season));
        });
    }

    /** 미국 날짜 usDate와 그 전날의 우리 팀 경기를 다시 받는다(끝난 경기도 박스스코어를 다시 받는다). */
    public IngestLog ingestGames(LocalDate usDate) {
        return runner.run(IngestKind.GAMES, steps -> steps.add(() -> gameIngest.refreshGames(usDate.minusDays(1), usDate, true)));
    }

    /**
     * 따라잡기(스케줄과 앱 시작 때). 필요한 것만 받는다.
     * <ol>
     *   <li>명단 선수 줄 만들기</li>
     *   <li>오늘 아직 안 받은 시즌 날짜(올해·내년, 하루 한 번. 지금 시즌을 정할 때 쓴다)</li>
     *   <li>오늘 아직 안 받은 선수의 정보·이동 기록</li>
     *   <li>이번 시즌을 아직 안 받은 선수의 시즌 백필(개막일이 지나 시즌이 바뀌면 새 시즌을 받는다)</li>
     *   <li>refreshGames면: 우리 팀의 오늘·어제(미국 날짜) 경기 갱신(갱신이 밀렸으면 밀린 날부터), 끝난 경기 재확인</li>
     *   <li>선발·교체를 모르는 이번 시즌 지난 경기를 최근 것부터 조금씩(LINEUP_GAMES_PER_RUN) 채우기</li>
     *   <li>경기 상세가 없거나 굳힐 때가 된 끝난 경기(메이저·마이너)를 최근 것부터 조금씩(DETAIL_GAMES_PER_RUN) 받기</li>
     *   <li>굳은 경기 상세는 있는데 공 기록이 없는 지난 경기를 최근 것부터 조금씩(TRACK_GAMES_PER_RUN) 채우기(이슈 #601).
     *       다 채우면 MLB를 부르지 않는다</li>
     *   <li>우리 선수 영상은 있는데 경기 하이라이트를 아직 안 물은 지난 경기를 조금씩(RECAP_GAMES_PER_RUN) 채우기(GameRecapIngest, 이슈 #629).
     *       다 채우면 MLB를 부르지 않는다</li>
     *   <li>저장된 경기 상세의 하이라이트 영어 제목 가운데 한국어 번역이 없거나 번역 규칙 판이 낡은 것을 조금씩(TITLES_PER_RUN) 옮기기
     *       (HighlightTitleIngest. MLB가 아니라 AI를 부른다. 실패해도 수집을 멈추지 않는다)</li>
     *   <li>오늘 아직 안 받은 선수의 MLB 안 위치·시즌별 기록(하루 한 번, LeaguePositionRefresher. lookAhead 단계보다도 뒤)</li>
     *   <li>한국인 메이저리거 역대 기록의 시즌별 개수 기록(명단 선수는 하루 한 번, 명단 밖 선수는 처음 한 번, KoreanRecordsRefresher)</li>
     *   <li>우리 선수 소속 팀의 순위표·팀 타자 기록(정규시즌 마지막 날까지 하루 한 번)과 다음 시즌 첫 경기(TeamSeasonRefresher, 이슈 #573)</li>
     *   <li>명단 선수가 메이저에서 뛴 지난 시즌 가운데 아직 안 받은 것을 한 번에 한 시즌씩(영상 목록에 쓴다, PastSeasonRefresher).
     *       뛴 시즌은 바로 앞 한국인 역대 기록 단계가 받아 둔 것을 본다</li>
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
        return runner.run(IngestKind.SCHEDULED, steps -> {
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
            steps.add(() -> gameDetailIngest.fillTracks(TRACK_GAMES_PER_RUN));
            steps.add(() -> gameRecapIngest.fill(RECAP_GAMES_PER_RUN));
            steps.add(() -> highlightTitleIngest.translate(TITLES_PER_RUN));
            if (lookAhead) {
                steps.add(gameIngest::lookAhead);
                steps.add(seasonMetricRefresher::refresh);
            }
            // 맨 뒤: 이 단계가 실패해도 앞 일정 보기(시즌 복귀)·성적표 수집이 그 실행에서 빠지지 않는다
            steps.add(leaguePositionRefresher::refresh);
            steps.add(koreanRecordsRefresher::refresh);
            steps.add(teamSeasonRefresher::refresh);
            steps.add(pastSeasonRefresher::refresh);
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
}
