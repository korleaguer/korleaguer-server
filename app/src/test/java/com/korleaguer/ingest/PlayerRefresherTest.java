package com.korleaguer.ingest;

import com.korleaguer.client.MlbApiException;
import com.korleaguer.client.MlbBlockedException;
import com.korleaguer.client.MlbMinorGames;
import com.korleaguer.client.MlbPerson;
import com.korleaguer.client.MlbScheduleGame;
import com.korleaguer.client.MlbTeam;
import com.korleaguer.client.MlbTransaction;
import com.korleaguer.client.SampleMlbClient;
import com.korleaguer.config.CurrentSeason;
import com.korleaguer.domain.AffiliationRepository;
import com.korleaguer.domain.Level;
import com.korleaguer.domain.MinorGameLog;
import com.korleaguer.domain.MinorGameLogRepository;
import com.korleaguer.domain.MinorSeason;
import com.korleaguer.domain.MinorSeasonRepository;
import com.korleaguer.domain.Player;
import com.korleaguer.domain.PlayerMove;
import com.korleaguer.domain.PlayerMoveRepository;
import com.korleaguer.domain.PlayerRepository;
import com.korleaguer.domain.TeamRepository;
import com.korleaguer.support.MutableClock;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 선수 정보·이동 기록 새로 받기: 팀 단계, 하루 한 번, 403/429 중단. 저장한 뒤 DB에서 다시 읽어 본다(저장을 되돌리지 않는다).
 * MLB만 가짜고 선수 목록·선수 저장·마이너 기록 저장은 실제 DB를 쓴다.
 * 수집은 MLB 선수 번호가 있는 선수를 모두 읽으므로, 샘플 선수가 없는 전용 DB를 쓴다(MLB 모드로 띄우고 자동 수집은 꺼져 있어
 * 시작 수집이 돌지 않는다). 쓰는 표는 테스트마다 앞에서 비운다.
 */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:player-refresher-test;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
        "korleaguer.data-source=mlb"
})
@ActiveProfiles("test")
class PlayerRefresherTest {

    private static final Instant NOW = Instant.parse("2026-11-10T03:00:00Z");
    private static final MlbTeam TWINS = new MlbTeam(142L, "Minnesota Twins", null, null, null);
    private static final MlbTeam SAINTS = new MlbTeam(1960L, "St. Paul Saints", null, null, 142L);
    private static final long GO_MLB_ID = 808970L;
    private static final long LEE_MLB_ID = 808982L;

    @Autowired
    private PlayerRepository players;

    @Autowired
    private PlayerWriter writer;

    @Autowired
    private MinorGameWriter minorWriter;

    @Autowired
    private MinorSeasonRepository minorSeasons;

    @Autowired
    private MinorGameLogRepository minorGameLogs;

    @Autowired
    private PlayerMoveRepository moves;

    @Autowired
    private AffiliationRepository affiliations;

    @Autowired
    private TeamRepository teams;

    /** 시즌은 테스트 설정이 2026으로 고정한다 */
    @Autowired
    private CurrentSeason currentSeason;

    private final MutableClock clock = new MutableClock(NOW);
    private final List<Long> askedTeams = new ArrayList<>();
    private final List<LocalDate[]> askedRanges = new ArrayList<>();
    private final List<Collection<Long>> askedPeople = new ArrayList<>();
    private final List<Collection<Long>> askedGames = new ArrayList<>();

    /** failTeams의 팀은 5xx, blockPeople이면 선수 정보에서 403, failGames면 마이너 경기 일정에서 5xx를 흉내 낸다. */
    private Set<Long> failTeams = Set.of();
    private boolean blockPeople;
    private boolean failGames;

    private Player go;
    private Player lee;
    private SampleMlbClient client;
    private PlayerRefresher refresher;

    @BeforeEach
    void setUp() {
        minorGameLogs.deleteAllInBatch();
        minorSeasons.deleteAllInBatch();
        moves.deleteAllInBatch();
        affiliations.deleteAllInBatch();
        players.deleteAllInBatch();
        teams.deleteAllInBatch();
        lee = player("이정후", LEE_MLB_ID);
        go = player("고우석", GO_MLB_ID);
        useMinorGames(Map.of());
    }

    @Test
    @DisplayName("팀이 메이저인지 마이너인지 알아내고 한 번 물은 팀은 다시 묻지 않는다")
    void levelFromTeamSportId() {
        // when // then
        assertThat(refresher.levelOf(142L)).isEqualTo(Level.MLB);      // MLB 구단은 묻지 않는다
        assertThat(refresher.levelOf(1960L)).isEqualTo(Level.MINORS);  // sport 11 = 트리플A
        assertThat(refresher.levelOf(4124L)).isEqualTo(Level.MINORS);  // sport 12 = 더블A
        assertThat(refresher.levelOf(1171L)).isNull();                 // 국가대표(sport 51)
        assertThat(refresher.levelOf(9999L)).isNull();                 // 없는 팀
        assertThat(refresher.levelOf(null)).isNull();
        assertThat(askedTeams).containsExactly(1960L, 4124L, 1171L, 9999L);

        // when
        // 한 번 물은 팀은 기억한다(모르는 팀도).
        refresher.levelOf(1960L);
        refresher.levelOf(1171L);
        refresher.levelOf(9999L);

        // then
        assertThat(askedTeams).hasSize(4);
    }

    @Test
    @DisplayName("팀 정보를 받지 못하면 기억하지 않고 다음에 다시 묻는다")
    void failedTeamLookupIsNotRemembered() {
        // given
        failTeams = Set.of(1960L);

        // when // then
        assertThat(refresher.levelOf(1960L)).isNull();

        // given
        failTeams = Set.of();

        // when // then
        assertThat(refresher.levelOf(1960L)).isEqualTo(Level.MINORS);
        assertThat(askedTeams).containsExactly(1960L, 1960L);
    }

    @Test
    @DisplayName("선수 정보는 한 번에 묻고 이동 기록 속 팀의 메이저·마이너 구분까지 저장한다")
    void savesPeopleInOneRequestWithMovesAndTeamLevels() {
        // when
        PlayerRefresher.Result result = refresher.refresh(false);

        // then
        assertThat(result.checked()).isEqualTo(2);
        assertThat(result.blocked()).isFalse();
        // 선수 정보는 한 번에, 이동 기록은 선수마다
        assertThat(askedPeople).singleElement()
                .satisfies(ids -> assertThat(ids).containsExactlyInAnyOrder(LEE_MLB_ID, GO_MLB_ID));
        // 지난 시즌 1월 1일 ~ 이번 시즌 12월 31일
        assertThat(askedRanges).hasSize(2);
        assertThat(askedRanges.getFirst()).containsExactly(LocalDate.of(2025, 1, 1), LocalDate.of(2026, 12, 31));
        Player savedGo = reload(go);
        assertThat(savedGo.getLevel()).isEqualTo(Level.MINORS);
        assertThat(savedGo.getLevelTeamName()).isEqualTo("St. Paul Saints");
        assertThat(savedGo.getLevelCheckedAt()).isEqualTo(NOW);
        Player savedLee = reload(lee);
        assertThat(savedLee.getLevel()).isEqualTo(Level.MLB);
        assertThat(savedLee.getLevelCheckedAt()).isEqualTo(NOW);
        // 이동 기록 속 팀의 단계: 미네소타(MLB 구단) → 세인트폴(트리플A), 펜서콜라(더블A), 국가대표(단계 없음)
        PlayerMove option = moves.findById(1L).orElseThrow();
        assertThat(option.getPlayer().getId()).isEqualTo(go.getId());
        assertThat(option.getFromLevel()).isEqualTo(Level.MLB);
        assertThat(option.getToLevel()).isEqualTo(Level.MINORS);
        assertThat(moves.findById(2L).orElseThrow().getToLevel()).isEqualTo(Level.MINORS);
        assertThat(moves.findById(3L).orElseThrow().getToLevel()).isNull();
        assertThat(result.describe()).isEqualTo("선수 정보·이동 기록 2명");
    }

    @Test
    @DisplayName("오늘 확인한 선수는 건너뛰고 강제로 받으면 모두 확인한다")
    void checkedTodayIsSkippedUnlessForced() {
        // given
        Instant goChecked = NOW.minusSeconds(3600);
        checked(go, Level.MINORS, "St. Paul Saints", goChecked);                                 // 오늘(UTC) 확인함
        checked(lee, Level.MLB, "San Francisco Giants", Instant.parse("2026-11-09T23:00:00Z")); // 어제

        // when
        PlayerRefresher.Result result = refresher.refresh(false);

        // then
        assertThat(result.checked()).isEqualTo(1);
        assertThat(askedPeople).singleElement().satisfies(ids -> assertThat(ids).containsExactly(LEE_MLB_ID));
        // 고우석은 다시 저장하지 않았다: 확인 시각이 그대로고 이동 기록도 없다
        assertThat(reload(go).getLevelCheckedAt()).isEqualTo(goChecked);
        assertThat(moves.count()).isZero();
        assertThat(reload(lee).getLevelCheckedAt()).isEqualTo(NOW);

        // when // then
        assertThat(refresher.refresh(true).checked()).isEqualTo(2);
        assertThat(reload(go).getLevelCheckedAt()).isEqualTo(NOW);
    }

    @Test
    @DisplayName("오늘 모두 받았으면 아무것도 묻지 않는다")
    void nothingToDoMakesNoRequest() {
        // given
        checked(go, Level.MINORS, "St. Paul Saints", NOW);
        checked(lee, Level.MLB, "San Francisco Giants", NOW);
        minorGamesFetched(go, NOW);
        minorGamesFetched(lee, NOW);

        // when
        PlayerRefresher.Result result = refresher.refresh(false);

        // then
        assertThat(client.requestCount()).isZero();
        assertThat(result.describe()).isEmpty();
    }

    @Test
    @DisplayName("선수 정보는 받았고 마이너 경기 기록만 없으면 그것만 묻는다")
    void minorGamesOnlyWhenPlayerCheckedButMinorsNotFetchedToday() {
        // given
        // 배포 직후처럼 선수 정보는 오늘 받았는데 고우석의 마이너 경기 수는 오늘 것이 없다
        Instant leeMinorsFetched = NOW.minusSeconds(3600);
        checked(go, Level.MINORS, "St. Paul Saints", NOW);
        checked(lee, Level.MLB, "San Francisco Giants", NOW);
        minorGamesFetched(lee, leeMinorsFetched);

        // when
        PlayerRefresher.Result result = refresher.refresh(false);

        // then
        assertThat(askedPeople).isEmpty();
        assertThat(askedRanges).isEmpty();
        assertThat(client.requestCount()).isEqualTo(1);
        assertThat(minorSeasons.find(go.getId(), 2026)).map(MinorSeason::getFetchedAt).contains(NOW);
        assertThat(minorSeasons.find(lee.getId(), 2026)).map(MinorSeason::getFetchedAt).contains(leeMinorsFetched);
        assertThat(result.checked()).isZero();
    }

    @Test
    @DisplayName("점수를 아직 모르는 마이너 경기의 일정만 한 번에 묻는다")
    void asksScheduleOnlyForMinorGamesWithoutFinalScores() {
        // given
        // 고우석은 마이너 경기 둘을 뛰었고 이정후는 마이너 경기가 없다
        useMinorGames(Map.of(GO_MLB_ID, new MlbMinorGames(2, 0)));

        // when
        PlayerRefresher.Result result = refresher.refresh(false);

        // then
        // 아직 일정을 모르는 고우석의 경기 둘만 한 번에 묻고, 받은 점수를 저장한다
        List<MinorGameLog> goGames = minorGames(go);
        assertThat(goGames).hasSize(2);
        assertThat(askedGames).containsExactly(goGames.stream().map(MinorGameLog::getGamePk).toList());
        assertThat(goGames).allSatisfy(game -> assertThat(game.getSchedule().isSettled()).isTrue());
        assertThat(minorGames(lee)).isEmpty();
        assertThat(result.checked()).isEqualTo(2);

        // given
        // 다음 날 다시 받으면 점수를 아는 경기라 일정을 묻지 않는다
        clock.advance(Duration.ofDays(1));

        // when
        refresher.refresh(false);

        // then
        // 경기별 기록은 다시 받았고(받은 시각이 다음 날), 일정은 묻지 않았다
        assertThat(minorSeasons.find(go.getId(), 2026)).map(MinorSeason::getFetchedAt).contains(clock.instant());
        assertThat(askedGames).hasSize(1);
    }

    @Test
    @DisplayName("마이너 경기 일정을 받지 못해도 멈추지 않고 모든 선수를 확인한다")
    void failedScheduleKeepsTheGameLogAndGoesOn() {
        // given
        useMinorGames(Map.of(GO_MLB_ID, new MlbMinorGames(1, 0), LEE_MLB_ID, new MlbMinorGames(1, 0)));
        failGames = true;

        // when
        PlayerRefresher.Result result = refresher.refresh(false);

        // then
        assertThat(askedGames).hasSize(2); // 두 선수 모두 물었고, 실패해도 멈추지 않는다
        // 경기별 기록은 저장하고 일정은 비워 둔다(다음 수집 때 다시 묻는다)
        assertThat(minorGames(go)).singleElement().satisfies(game -> assertThat(game.getSchedule()).isNull());
        assertThat(minorGames(lee)).singleElement().satisfies(game -> assertThat(game.getSchedule()).isNull());
        assertThat(result.checked()).isEqualTo(2);
        assertThat(result.failed()).isZero();
    }

    @Test
    @DisplayName("MLB가 요청을 막으면 선수를 저장하지 않고 멈춘다")
    void blockedStopsTheRun() {
        // given
        blockPeople = true;

        // when
        PlayerRefresher.Result result = refresher.refresh(false);

        // then
        assertThat(result.blocked()).isTrue();
        assertThat(result.checked()).isZero();
        assertThat(client.requestCount()).isEqualTo(1); // 이동 기록은 묻지 않는다
        assertThat(reload(go).getLevelCheckedAt()).isNull();
        assertThat(reload(lee).getLevelCheckedAt()).isNull();
        assertThat(moves.count()).isZero();
        assertThat(result.describe()).contains("중단");
    }

    @Test
    @DisplayName("정보를 찾지 못한 선수는 건너뛰고 나머지 선수를 이어서 확인한다")
    void unknownPersonIsSkippedAndOthersContinue() {
        // given
        // 이정후는 오늘 이미 확인했다. MLB에 없는 번호의 선수와 고우석만 확인한다
        Player stranger = player("모르는선수", 111111L);
        checked(lee, Level.MLB, "San Francisco Giants", NOW);
        minorGamesFetched(lee, NOW);

        // when
        PlayerRefresher.Result result = refresher.refresh(false);

        // then
        assertThat(result.failed()).isEqualTo(1);
        assertThat(result.checked()).isEqualTo(1);
        assertThat(result.describe()).contains("실패 1명");
        // 실패한 선수는 확인 시각을 남기지 않는다(다음 수집 때 다시 묻는다).
        assertThat(reload(stranger).getLevelCheckedAt()).isNull();
        assertThat(reload(go).getLevelCheckedAt()).isEqualTo(NOW);
    }

    /** 질문을 적어 두는 샘플 클라이언트로 수집기를 다시 만든다. minorGames는 MLB 선수 번호 → 마이너 경기 수 */
    private void useMinorGames(Map<Long, MlbMinorGames> minorGames) {
        client = new SampleMlbClient(SampleMlbClient.Data.empty()
                .withPeople(List.of(MlbPerson.of(GO_MLB_ID, "Woo-Suk Go", SAINTS),
                        MlbPerson.of(LEE_MLB_ID, "Jung Hoo Lee",
                                new MlbTeam(137L, "San Francisco Giants", null, null, null))))
                .withTeams(List.of(team(1960L, 11L), team(1171L, 51L), team(4124L, 12L)))
                .withTransactions(List.of(move(1L, "2026-07-21", "OPT", TWINS, SAINTS),
                        move(2L, "2026-04-04", "SC", null,
                                new MlbTeam(4124L, "Pensacola Blue Wahoos", null, null, null)),
                        move(3L, "2026-02-05", "SC", null, new MlbTeam(1171L, "Korea", null, null, null))))
                .withMinorGames(minorGames)) {

            @Override
            public List<MlbPerson> getPeople(Collection<Long> personIds) {
                askedPeople.add(personIds);
                List<MlbPerson> people = super.getPeople(personIds);
                if (blockPeople) {
                    throw new MlbBlockedException("403", null);
                }
                return people;
            }

            @Override
            public List<MlbTransaction> getTransactions(long personId, LocalDate startDate, LocalDate endDate) {
                askedRanges.add(new LocalDate[]{startDate, endDate});
                return super.getTransactions(personId, startDate, endDate);
            }

            @Override
            public List<MlbScheduleGame> getGames(Collection<Long> gamePks) {
                askedGames.add(List.copyOf(gamePks));
                List<MlbScheduleGame> games = super.getGames(gamePks);
                if (failGames) {
                    throw new MlbApiException("502", null);
                }
                return games;
            }

            @Override
            public MlbTeam getTeam(long teamId) {
                askedTeams.add(teamId);
                MlbTeam team = super.getTeam(teamId);
                if (failTeams.contains(teamId)) {
                    throw new MlbApiException("502", null);
                }
                return team;
            }
        };
        refresher = new PlayerRefresher(client, players, writer, minorWriter, minorSeasons, currentSeason, clock);
    }

    private Player player(String nameKo, long mlbId) {
        Player player = new Player(nameKo);
        player.changeMlbId(mlbId);
        return players.save(player);
    }

    /** 선수 정보를 그 시각에 받아 둔 것으로 저장한다 */
    private void checked(Player player, Level level, String teamName, Instant checkedAt) {
        Player saved = reload(player);
        saved.updateLevel(level, teamName, checkedAt);
        players.save(saved);
    }

    /** 이번 시즌 마이너 경기 수를 그 시각에 받아 둔 것으로 저장한다 */
    private void minorGamesFetched(Player player, Instant fetchedAt) {
        MinorSeason row = new MinorSeason(player, 2026);
        row.update(0, 0, fetchedAt);
        minorSeasons.save(row);
    }

    private Player reload(Player player) {
        return players.findById(player.getId()).orElseThrow();
    }

    /** DB에 저장된 그 선수의 이번 시즌 마이너 경기 줄(오래된 경기부터) */
    private List<MinorGameLog> minorGames(Player player) {
        return minorGameLogs.findSeason(List.of(player.getId()), 2026).stream()
                .sorted(Comparator.comparing(MinorGameLog::getGameDate).thenComparing(MinorGameLog::getGamePk))
                .toList();
    }

    private static MlbTeam team(long id, long sportId) {
        return new MlbTeam(id, "Team " + id, null, new MlbTeam.Sport(sportId, null), null);
    }

    private static MlbTransaction move(long id, String date, String typeCode, MlbTeam from, MlbTeam to) {
        return new MlbTransaction(id, MlbPerson.of(GO_MLB_ID, "Woo-Suk Go", null), date, date, typeCode, typeCode,
                typeCode + " move", from, to);
    }
}
