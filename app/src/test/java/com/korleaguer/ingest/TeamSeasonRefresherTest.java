package com.korleaguer.ingest;

import com.korleaguer.client.MlbApiException;
import com.korleaguer.client.MlbBlockedException;
import com.korleaguer.client.MlbClient;
import com.korleaguer.client.MlbPerson;
import com.korleaguer.client.MlbScheduleGame;
import com.korleaguer.client.MlbSeasonSplit;
import com.korleaguer.client.MlbStanding;
import com.korleaguer.client.MlbTeam;
import com.korleaguer.client.SampleMlbClient;
import com.korleaguer.config.CurrentSeason;
import com.korleaguer.domain.Affiliation;
import com.korleaguer.domain.AffiliationRepository;
import com.korleaguer.domain.GameRepository;
import com.korleaguer.domain.MlbAsk;
import com.korleaguer.domain.MlbAskRepository;
import com.korleaguer.domain.SeasonDates;
import com.korleaguer.domain.SeasonDatesRepository;
import com.korleaguer.domain.Team;
import com.korleaguer.domain.TeamHitter;
import com.korleaguer.domain.TeamHitterRepository;
import com.korleaguer.domain.TeamStanding;
import com.korleaguer.domain.TeamStandingRepository;
import com.korleaguer.support.CommittedDbTest;
import com.korleaguer.support.MutableClock;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 팀 칸 수집(이슈 #573): 순위표·팀 타자 기록을 처음 받고, 정규시즌 마지막 날까지 하루 한 번 다시 받고, 끝난 뒤 한 번 더 받으면 멈춘다.
 * 다음 시즌 개막일을 알면 앞 경기가 없는 팀만 개막 일정을 받는다. 실패는 그 건만 건너뛰고 403/429는 멈춘다.
 * 순위·팀 타자 표는 실제 DB에 저장하고 다시 읽어 본다. MLB는 가짜다. 대상 팀(소속)·앞 경기·시즌 날짜는 mock으로 준다
 * (함께 쓰는 DB에는 샘플 수집이 남긴 소속·경기가 있어 실제로 읽으면 테스트마다 대상이 달라진다).
 * 두 표와 이 수집기가 쓰는 물은 기록(STANDINGS·TEAM_HITTERS·OPENING_GAMES)은 샘플 수집도 넣으므로 테스트 앞뒤로 지운다.
 */
@CommittedDbTest
class TeamSeasonRefresherTest {

    // 2026-12-13(UTC, 미국 날짜도 12월 13일). 지금 시즌은 2026, 정규시즌 마지막 날은 9월 27일
    private static final Instant NOW = Instant.parse("2026-12-13T11:00:00Z");
    private static final long GIANTS = 137L;
    private static final long DODGERS = 119L;

    private final MutableClock clock = new MutableClock(NOW);
    private final AffiliationRepository affiliations = mock(AffiliationRepository.class);
    private final GameRepository games = mock(GameRepository.class);
    private final SeasonDatesRepository seasonDates = mock(SeasonDatesRepository.class);
    private final CurrentSeason currentSeason = mock(CurrentSeason.class);
    private final GameWriter gameWriter = mock(GameWriter.class);
    /** MLB에 물은 것: "standings 2026", "hitters 137", "schedule [137] 2027-03-25~2027-04-08" */
    private final List<String> asked = new ArrayList<>();
    private final Set<String> failing = new HashSet<>();
    private final Set<String> blocked = new HashSet<>();
    private List<MlbSeasonSplit> giantsHitters;

    private TeamSeasonRefresher refresher;

    @Autowired
    private TeamSeasonWriter writer;

    @Autowired
    private TeamStandingRepository standings;

    @Autowired
    private TeamHitterRepository hitters;

    @Autowired
    private MlbAskRepository asks;

    @BeforeEach
    void setUp() {
        clearStored();
        when(currentSeason.current()).thenReturn(2026);
        // 소속 mock은 when(...) 밖에서 먼저 만든다(안에서 만들면 stubbing이 겹친다)
        List<Affiliation> current = List.of(affiliation(GIANTS), affiliation(DODGERS), affiliation(GIANTS));
        when(affiliations.findAllCurrent()).thenReturn(current);
        when(seasonDates.findById(2026)).thenReturn(Optional.of(dates(2026, "2026-03-25", "2026-09-27")));
        when(seasonDates.findById(2027)).thenReturn(Optional.empty());
        // 앞으로 잡힌 경기는 없다
        when(games.existsTeamGameBetween(anyCollection(), any(), any())).thenReturn(false);
        when(gameWriter.saveGames(any(), any())).thenReturn(List.of(1L, 2L));
        // 이정후(타석 579) + 동료 둘 + 타석 없는 대주자
        giantsHitters = List.of(hitter(808982L, 143, 579, 149, 10, 12), hitter(1L, 150, 600, 160, 20, 5),
                hitter(2L, 40, 120, 30, 1, 1), hitter(3L, 6, 0, 0, 0, 2));
        refresher = new TeamSeasonRefresher(client(), writer, gameWriter, affiliations, games, seasonDates,
                currentSeason, asks, clock);
    }

    @AfterEach
    void tearDown() {
        clearStored();
    }

    private void clearStored() {
        standings.deleteAllInBatch();
        hitters.deleteAllInBatch();
        asks.deleteAll(asks.findAll().stream()
                .filter(ask -> ask.getSubject() == MlbAsk.Subject.STANDINGS
                        || ask.getSubject() == MlbAsk.Subject.TEAM_HITTERS
                        || ask.getSubject() == MlbAsk.Subject.OPENING_GAMES)
                .toList());
    }

    @Test
    @DisplayName("순위표와 팀마다 타자 기록을 받아 경기 차를 수로 바꾸고 타석 없는 선수는 빼고 저장한다")
    void savesStandingsAndTeamHitters() {
        // when
        String message = refresher.refresh();

        // then
        // 같은 팀 소속이 둘이어도 팀마다 한 번만 묻는다
        assertThat(asked).containsExactly("standings 2026", "hitters 119", "hitters 137");
        assertThat(message).isEqualTo("순위표 3팀, 팀 타자 2팀");
        TeamStanding giants = standings.findBySeasonAndMlbTeamId(2026, GIANTS).orElseThrow();
        assertThat(giants.getWins()).isEqualTo(65);
        assertThat(giants.getDivisionId()).isEqualTo(203L);
        assertThat(giants.getDivisionRank()).isEqualTo(4);
        assertThat(giants.getGamesBack()).isEqualTo(35.0);
        assertThat(giants.getWildCardRank()).isEqualTo(11);
        assertThat(giants.getWildCardGamesBack()).isEqualTo(23.0);
        // 지구 1위는 와일드카드가 없고, 와일드카드 자리를 지킨 팀은 앞선 만큼 음수다
        TeamStanding dodgers = standings.findBySeasonAndMlbTeamId(2026, DODGERS).orElseThrow();
        assertThat(dodgers.getGamesBack()).isZero();
        assertThat(dodgers.getWildCardRank()).isNull();
        assertThat(dodgers.getWildCardGamesBack()).isNull();
        assertThat(standings.findBySeasonAndMlbTeamId(2026, 135L).orElseThrow().getWildCardGamesBack())
                .isEqualTo(-3.0);
        assertThat(hitters.findBySeasonAndMlbTeamId(2026, GIANTS)).extracting(TeamHitter::getPersonId)
                .containsExactlyInAnyOrder(808982L, 1L, 2L);

        // given
        // 정규시즌이 끝난 뒤에 받았으니 다음 날부터는 다시 묻지 않는다
        clock.advance(Duration.ofDays(1));
        asked.clear();

        // when
        refresher.refresh();

        // then
        assertThat(asked).isEmpty();
    }

    @Test
    @DisplayName("정규시즌 마지막 날까지는 하루 한 번 다시 받고 마지막 날 뒤 한 번 더 받으면 멈춘다")
    void refreshesDailyUntilTheDayAfterTheSeasonEnds() {
        // given
        // 9월 26일 오후(미국 날짜도 9월 26일)
        clock.set(Instant.parse("2026-09-26T18:00:00Z"));
        refresher.refresh();
        asked.clear();

        // when
        // 같은 날 다시
        refresher.refresh();

        // then
        assertThat(asked).isEmpty();

        // given
        // 다음 날(마지막 날). 동료 하나가 빠져 온다
        clock.advance(Duration.ofDays(1));
        giantsHitters = giantsHitters.subList(0, 2);

        // when
        refresher.refresh();

        // then
        assertThat(asked).containsExactly("standings 2026", "hitters 119", "hitters 137");
        assertThat(hitters.findBySeasonAndMlbTeamId(2026, GIANTS)).extracting(TeamHitter::getPersonId)
                .containsExactlyInAnyOrder(808982L, 1L);

        // given
        // 마지막 날 다음 날: 마지막 경기 결과까지 한 번 더
        clock.advance(Duration.ofDays(1));
        asked.clear();

        // when
        refresher.refresh();

        // then
        assertThat(asked).containsExactly("standings 2026", "hitters 119", "hitters 137");

        // given
        // 그다음 날부터는 묻지 않는다
        clock.advance(Duration.ofDays(1));
        asked.clear();

        // when
        refresher.refresh();

        // then
        assertThat(asked).isEmpty();
    }

    @Test
    @DisplayName("다음 시즌 개막일을 알면 앞 경기가 없는 팀만 개막부터 2주 일정을 하루 한 번 받는다")
    void fetchesOpeningGamesOfTeamsWithoutUpcomingGames() {
        // given
        refresher.refresh();
        asked.clear();
        // 2027 개막일이 발표됐고 다저스는 앞 경기가 이미 저장돼 있다
        when(seasonDates.findById(2027)).thenReturn(Optional.of(dates(2027, "2027-03-25", "2027-09-26")));
        when(games.existsTeamGameBetween(eq(List.of(DODGERS)), any(), any())).thenReturn(true);

        // when
        String message = refresher.refresh();

        // then
        assertThat(asked).containsExactly("schedule [137] 2027-03-25~2027-04-08");
        assertThat(message).isEqualTo("2027 개막 일정 2경기");

        // given
        asked.clear();

        // when
        // 같은 날은 다시 묻지 않는다
        refresher.refresh();

        // then
        assertThat(asked).isEmpty();
    }

    @Test
    @DisplayName("받다 실패한 것만 건너뛰어 다음 수집 때 다시 묻고 403이면 멈춘다")
    void skipsFailuresAndStopsWhenBlocked() {
        // given
        failing.add("hitters 137");

        // when
        String message = refresher.refresh();

        // then
        assertThat(message).isEqualTo("순위표 3팀, 팀 타자 1팀, 팀 정보 실패 1건");
        assertThat(hitters.findBySeasonAndMlbTeamId(2026, GIANTS)).isEmpty();

        // given
        failing.clear();
        asked.clear();

        // when
        refresher.refresh();

        // then
        assertThat(asked).containsExactly("hitters 137");

        // given
        clearStored();
        blocked.add("standings 2026");

        // when // then
        assertThatThrownBy(refresher::refresh).isInstanceOf(MlbBlockedException.class);
    }

    private MlbClient client() {
        return new SampleMlbClient(SampleMlbClient.Data.empty()) {
            @Override
            public List<MlbStanding> getStandings(int season) {
                call("standings " + season);
                // 내셔널리그 서부 일부(2026 최종): 다저스 1위, 파드리스 와일드카드 1위(+3.0), 자이언츠 4위
                return List.of(standing(DODGERS, 100, 62, "1", "-", null, "-"),
                        standing(135L, 91, 71, "2", "9.0", "1", "+3.0"),
                        standing(GIANTS, 65, 97, "4", "35.0", "11", "23.0"),
                        // MLB 구단이 아닌 줄은 건너뛴다
                        standing(999L, 1, 1, "1", "-", null, "-"));
            }

            @Override
            public List<MlbSeasonSplit> getTeamHitting(long teamId, int season) {
                call("hitters " + teamId);
                return teamId == GIANTS ? giantsHitters : List.of(hitter(808975L, 43, 131, 30, 1, 5));
            }

            @Override
            public List<MlbScheduleGame> getSchedule(Collection<Long> teamIds, LocalDate startDate,
                                                     LocalDate endDate) {
                call("schedule " + teamIds + " " + startDate + "~" + endDate);
                return List.of();
            }

            private void call(String call) {
                asked.add(call);
                if (blocked.contains(call)) {
                    throw new MlbBlockedException("MLB refused (403)", null);
                }
                if (failing.contains(call)) {
                    throw new MlbApiException("MLB request failed: " + call + " (500)", null);
                }
            }
        };
    }

    private static MlbStanding standing(long teamId, int wins, int losses, String divisionRank, String gamesBack,
                                        String wildCardRank, String wildCardGamesBack) {
        return new MlbStanding(104L, 203L, new MlbStanding.TeamRecord(new MlbTeam(teamId, null, null, null, null),
                wins, losses, divisionRank, gamesBack, wildCardRank, wildCardGamesBack));
    }

    private static MlbSeasonSplit hitter(long personId, int games, int plateAppearances, int hits, int homeRuns,
                                         int stolenBases) {
        MlbSeasonSplit.Stat stat = new MlbSeasonSplit.Stat(plateAppearances, null, null, null, null, null, games,
                homeRuns, null, null, null, null, null, null, null, null, null, null, null, hits, null, stolenBases,
                null, null);
        return new MlbSeasonSplit("2026", 1, null, MlbPerson.of(personId, "Hitter " + personId, null), null, stat);
    }

    private static Affiliation affiliation(long teamId) {
        Affiliation affiliation = mock(Affiliation.class);
        when(affiliation.getTeam()).thenReturn(new Team(teamId));
        return affiliation;
    }

    private static SeasonDates dates(int season, String start, String end) {
        SeasonDates dates = new SeasonDates(season);
        dates.update(LocalDate.parse(start), LocalDate.parse(end), null, NOW);
        return dates;
    }
}
