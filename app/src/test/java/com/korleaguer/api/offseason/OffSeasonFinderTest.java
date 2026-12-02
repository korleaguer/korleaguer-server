package com.korleaguer.api.offseason;

import com.korleaguer.api.player.RosterMember;
import com.korleaguer.config.CurrentSeason;
import com.korleaguer.config.DataMode;
import com.korleaguer.config.KorleaguerProperties;
import com.korleaguer.domain.Game;
import com.korleaguer.domain.GameRepository;
import com.korleaguer.domain.Player;
import com.korleaguer.domain.SeasonDates;
import com.korleaguer.domain.SeasonDatesRepository;
import com.korleaguer.domain.SeasonType;
import com.korleaguer.domain.Team;
import com.korleaguer.domain.TeamRepository;
import com.korleaguer.domain.TrackedTeamGames;
import com.korleaguer.support.GameStatus;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 비시즌 판단: 최근 일주일 안에 시작한 우리 선수 구단 경기가 없고 정규시즌 기간도 아니면 비시즌.
 * 다음 개막일과 남은 날(미국 날짜), 개막일을 모르면 비워 둔다.
 * <p>
 * 경기와 시즌 날짜를 실제 DB에 넣고 읽는다. 공용 테스트 DB의 샘플 경기는 2026년 9월 23~27일뿐이라 이 테스트의 날짜에는
 * 경기가 없다. '우리 선수 구단'은 샘플 명단에서 메이저에 있는 선수의 구단이다. 지금 시즌은 앱 설정으로 고정하지 않고
 * 운영처럼 그 시각과 저장된 개막일로 정한다. 읽기만 확인하므로 테스트가 끝나면 되돌린다(@Transactional).
 */
@SpringBootTest
@ActiveProfiles("test")
@Transactional
class OffSeasonFinderTest {

    // 미국 동부 2026-11-11 07:00. 2026 정규시즌(3/25~9/27)이 끝났다.
    private static final Instant NOV_11 = Instant.parse("2026-11-11T12:00:00Z");

    @Autowired
    private TrackedTeamGames trackedTeams;

    @Autowired
    private SeasonDatesRepository seasonDates;

    @Autowired
    private GameRepository games;

    @Autowired
    private TeamRepository teams;

    @BeforeEach
    void setUp() {
        // 시작 수집(샘플)이 넣은 시즌 날짜를 지우고 2026만 둔다(테스트가 끝나면 함께 되돌린다)
        seasonDates.deleteAllInBatch();
        seasonDates.save(dates(2026, "2026-03-25", "2026-09-27"));
    }

    @Test
    @DisplayName("우리 선수 구단이 이번 주에 경기했으면 비시즌이 아니다")
    void ourTeamsPlayedThisWeekSoInSeason() {
        // given
        assertNoSampleGamesBeforeNov11();
        ourGame(NOV_11.minus(Duration.ofDays(3)));

        // when // then
        assertThat(finderAt(NOV_11).find(roster(1L, 2L), NOV_11)).isNull();
    }

    @ParameterizedTest(name = "{0} 시작한 경기가 있으면 시즌 중인가: {2}")
    @CsvSource({
            "7일 전에, PT168H, true",
            "7일하고 1초 전에, PT168H1S, false",
            "1시간 뒤에, PT-1H, false",
    })
    @DisplayName("7일 전에 시작한 경기까지 시즌 중으로 보고, 그보다 이른 경기와 아직 시작하지 않은 경기는 보지 않는다")
    void onlyGamesStartedWithinTheLastSevenDaysCount(String label, Duration before, boolean inSeason) {
        // given
        assertNoSampleGamesBeforeNov11();
        ourGame(NOV_11.minus(before));

        // when // then
        assertThat(finderAt(NOV_11).inSeason(NOV_11)).isEqualTo(inSeason);
    }

    @Test
    @DisplayName("비시즌이면 다음 시즌 개막일까지 남은 날을 센다")
    void offSeasonCountsDaysToNextOpeningDay() {
        // given
        seasonDates.save(dates(2027, "2027-03-25", "2027-09-26"));

        // when // then
        assertThat(finderAt(NOV_11).find(roster(1L, 2L, 3L), NOV_11)).isEqualTo(
                new OffSeason(2026, 2027, LocalDate.parse("2027-03-25"), 134, List.of(1L, 2L, 3L), List.of()));
    }

    @Test
    @DisplayName("다음 개막일이 아직 없으면 개막일과 남은 날을 비워 둔다")
    void unannouncedOpeningDayStaysEmpty() {
        // when
        OffSeason off = finderAt(NOV_11).find(roster(1L), NOV_11);

        // then
        assertThat(off.nextSeason()).isEqualTo(2027);
        assertThat(off.nextOpeningDay()).isNull();
        assertThat(off.daysToOpening()).isNull();
    }

    @Test
    @DisplayName("정규시즌 기간에는 일주일 동안 구단 경기가 없어도 비시즌이 아니다")
    void quietWeekInsideTheRegularSeasonIsStillInSeason() {
        // given
        Instant july = Instant.parse("2026-07-15T12:00:00Z");

        // when // then
        // 7월: 우리 선수가 모두 부상·마이너라 일주일 동안 구단 경기가 없어도 시즌이 끝난 게 아니다
        assertThat(finderAt(july).find(roster(1L), july)).isNull();
    }

    @Test
    @DisplayName("포스트시즌 중이라도 우리 선수 구단 경기가 일주일 없으면 비시즌이다")
    void eliminatedFromThePostseasonIsOffSeason() {
        // given
        // 10/20: 포스트시즌은 이어지지만 우리 선수 구단 경기가 일주일 없다(모두 탈락)
        seasonDates.save(dates(2027, "2027-03-25", "2027-09-26"));
        Instant october = Instant.parse("2026-10-20T12:00:00Z");

        // when
        OffSeason off = finderAt(october).find(roster(1L), october);

        // then
        assertThat(off.season()).isEqualTo(2026);
        assertThat(off.daysToOpening()).isEqualTo(156);
    }

    @Test
    @DisplayName("개막 전날은 하루 남은 비시즌이고 개막일에는 시즌 중이다")
    void dayBeforeOpeningIsOneDayLeftAndOpeningDayStartsTheSeason() {
        // given
        seasonDates.save(dates(2027, "2027-03-25", "2027-09-26"));
        Instant dayBefore = Instant.parse("2027-03-24T13:00:00Z");

        // when
        // 개막 전날(미국 날짜): 지금 시즌은 아직 2026이다
        OffSeason off = finderAt(dayBefore).find(roster(1L), dayBefore);

        // then
        assertThat(off.season()).isEqualTo(2026);
        assertThat(off.nextOpeningDay()).isEqualTo(LocalDate.parse("2027-03-25"));
        assertThat(off.daysToOpening()).isEqualTo(1);

        // given
        Instant openingDay = Instant.parse("2027-03-25T13:00:00Z");

        // when // then
        // 개막일(미국 날짜)이 되면 지금 시즌이 2027로 넘어가고 정규시즌 기간이라, 첫 경기 전이어도 시즌 중이다
        assertThat(finderAt(openingDay).find(roster(1L), openingDay)).isNull();
    }

    /**
     * 전제: 공용 DB의 샘플 경기가 11/11 앞 일주일에 없다. 샘플에 그 무렵 경기가 생기면 이 테스트가 넣은 경기가 없어도 시즌 중이라
     * '이번 주에 경기했으면 시즌 중'을 확인하지 못하고 통과한다.
     */
    private void assertNoSampleGamesBeforeNov11() {
        assertThat(finderAt(NOV_11).inSeason(NOV_11)).isFalse();
    }

    /** 지금 시즌을 운영처럼 now와 저장된 개막일로 정하는 OffSeasonFinder */
    private OffSeasonFinder finderAt(Instant now) {
        CurrentSeason currentSeason = new CurrentSeason(new KorleaguerProperties(null, null, null, null, null, null),
                DataMode.MLB, seasonDates, Clock.fixed(now, ZoneOffset.UTC));
        return new OffSeasonFinder(trackedTeams, seasonDates, currentSeason);
    }

    /** 우리 선수 구단(샘플 명단에서 메이저 선수의 구단)의 정규시즌 경기 하나 */
    private void ourGame(Instant start) {
        List<Long> ours = trackedTeams.teamIds();
        Team home = teams.findById(ours.getFirst()).orElseThrow();
        Team away = teams.findAll().stream().filter(t -> !ours.contains(t.getMlbTeamId())).findFirst().orElseThrow();
        Game game = new Game(990_001L);
        game.update(2026, SeasonType.REGULAR.stored(), start, home, away, null, null, GameStatus.SCHEDULED.value(), null);
        games.save(game);
    }

    private static List<RosterMember> roster(Long... ids) {
        return Arrays.stream(ids).map(id -> {
            Player player = new Player("선수" + id);
            ReflectionTestUtils.setField(player, "id", id);
            return new RosterMember(player, null, false);
        }).toList();
    }

    private static SeasonDates dates(int season, String start, String end) {
        SeasonDates dates = new SeasonDates(season);
        dates.update(LocalDate.parse(start), LocalDate.parse(end), null, Instant.parse(season + "-01-02T00:00:00Z"));
        return dates;
    }
}
