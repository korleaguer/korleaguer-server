package com.korleaguer.api.season;

import com.korleaguer.domain.Batting;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

import static org.assertj.core.api.Assertions.assertThat;

/** 시즌 중 홈 층 줄의 최근 폼: 10경기 창 wRC+ 점 20개, 최근 10경기 OPS·타석, 그 앞 10경기 OPS */
class RecentFormTest {

    private static final LeagueEnv LEAGUE = new LeagueEnv(0.314, 0.117, 4.2);
    private static final Function<String, LeagueEnv> MLB_AND_AAA = Map.of("MLB", LEAGUE, "AAA", LEAGUE)::get;
    private static final LocalDate OPENING = LocalDate.of(2026, 3, 26);

    /** 4타수 2안타(2루타 1) 볼넷 1: 5타석, wOBA .565 → 리그 .314 기준 wRC+ 272.7, OPS 1.350 */
    private static Batting good() {
        return BattingLine.atBats(4).runs(1).hits(2).doubles(1).rbi(1).walks(1).build();
    }

    /** 4타수 무안타: 4타석, wRC+ 0, OPS .000 */
    private static Batting hitless() {
        return BattingLine.atBats(4).strikeouts(2).build();
    }

    /** 개막일부터 하루에 한 경기씩 */
    private static List<RecentForm.Game> games(int count, String stage, Batting batting, int startDay) {
        List<RecentForm.Game> out = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            out.add(new RecentForm.Game(OPENING.plusDays(startDay + i), stage, batting));
        }
        return out;
    }

    @ParameterizedTest(name = "{0}경기면 폼이 있나: {1}")
    @CsvSource({"9, false", "10, true"})
    @DisplayName("이번 시즌 경기가 10경기보다 적으면 폼이 없다")
    void needsTenGames(int count, boolean present) {
        // given
        List<RecentForm.Game> season = games(count, "MLB", good(), 0);

        // when
        RecentForm form = RecentForm.of(season, MLB_AND_AAA);

        // then
        assertThat(form != null).isEqualTo(present);
    }

    @Test
    @DisplayName("10경기를 치르면 점이 하나이고, 그 점은 그 10경기의 wRC+다")
    void tenGamesMakeOnePoint() {
        // given
        List<RecentForm.Game> season = games(10, "MLB", good(), 0);

        // when
        RecentForm form = RecentForm.of(season, MLB_AND_AAA);

        // then
        assertThat(form.points()).containsExactly(new RecentForm.Point(OPENING.plusDays(9), 272.7));
        assertThat(form.ops()).isEqualTo(1.35);
        assertThat(form.plateAppearances()).isEqualTo(50);
        assertThat(form.previousOps()).isNull();
    }

    @Test
    @DisplayName("경기가 많으면 마지막 20경기만 점이 되고 점마다 그 경기까지 10경기를 잰다")
    void keepsLastTwentyPoints() {
        // given
        // 15경기 무안타 뒤 15경기 2안타: 마지막 20점 중 첫 점(11번째 경기까지 10경기)은 무안타뿐이라 0,
        // 마지막 점은 2안타 경기뿐이라 272.7
        List<RecentForm.Game> season = new ArrayList<>(games(15, "MLB", hitless(), 0));
        season.addAll(games(15, "MLB", good(), 15));

        // when
        RecentForm form = RecentForm.of(season, MLB_AND_AAA);

        // then
        assertThat(form.points()).hasSize(20);
        assertThat(form.points().getFirst()).isEqualTo(new RecentForm.Point(OPENING.plusDays(10), 0.0));
        assertThat(form.points().getLast()).isEqualTo(new RecentForm.Point(OPENING.plusDays(29), 272.7));
    }

    @ParameterizedTest(name = "{0}경기면 10경기 전 OPS가 있나: {1}")
    @CsvSource({"19, false", "20, true"})
    @DisplayName("최근 10경기 앞에 10경기가 더 있어야 10경기 전 OPS를 낸다")
    void previousOpsNeedsTwentyGames(int count, boolean present) {
        // given
        List<RecentForm.Game> season = games(count, "MLB", good(), 0);

        // when
        RecentForm form = RecentForm.of(season, MLB_AND_AAA);

        // then
        assertThat(form.previousOps() != null).isEqualTo(present);
    }

    @Test
    @DisplayName("10경기 전 OPS는 최근 10경기 바로 앞 10경기로 센다")
    void previousOpsIsTheTenGamesBefore() {
        // given
        List<RecentForm.Game> season = new ArrayList<>(games(10, "MLB", hitless(), 0));
        season.addAll(games(10, "MLB", good(), 10));

        // when
        RecentForm form = RecentForm.of(season, MLB_AND_AAA);

        // then
        assertThat(form.previousOps()).isEqualTo(0.0);
        assertThat(form.ops()).isEqualTo(1.35);
    }

    @Test
    @DisplayName("10경기가 메이저와 트리플A에 걸치면 단계마다 잰 값을 타석 수로 가중 평균한다")
    void mixedStagesAreWeightedByPlateAppearances() {
        // given
        // 메이저 5경기 무안타(20타석, 0) + 트리플A 5경기 2안타(25타석, 272.7) → (0×20 + 272.7×25) ÷ 45 = 151.5
        List<RecentForm.Game> season = new ArrayList<>(games(5, "MLB", hitless(), 0));
        season.addAll(games(5, "AAA", good(), 5));

        // when
        RecentForm form = RecentForm.of(season, MLB_AND_AAA);

        // then
        assertThat(form.points()).extracting(RecentForm.Point::wrcPlus).containsExactly(151.5);
    }

    @Test
    @DisplayName("리그 평균을 모르는 단계가 든 10경기는 점을 빼지만 OPS는 낸다")
    void unknownLeagueDropsThePoint() {
        // given
        // 더블A 평균은 없다: 더블A 1경기 + 메이저 10경기면 첫 창(더블A 포함)은 빠지고 둘째 창만 남는다
        List<RecentForm.Game> season = new ArrayList<>(games(1, "AA", good(), 0));
        season.addAll(games(10, "MLB", good(), 1));

        // when
        RecentForm form = RecentForm.of(season, MLB_AND_AAA);

        // then
        assertThat(form.points()).containsExactly(new RecentForm.Point(OPENING.plusDays(10), 272.7));
        assertThat(form.ops()).isEqualTo(1.35);
    }

    @Test
    @DisplayName("경기는 날짜순으로 잇고 타격 기록이 없는 경기는 세지 않는다")
    void sortsByDateAndSkipsGamesWithoutBatting() {
        // given
        // 날짜가 뒤섞여 와도 마지막 날의 무안타 경기가 끝점이다. 타격 기록이 없는 경기는 열 경기에 들지 않는다
        List<RecentForm.Game> season = new ArrayList<>();
        season.add(new RecentForm.Game(OPENING.plusDays(20), "MLB", hitless()));
        season.addAll(games(9, "MLB", good(), 0));
        season.add(new RecentForm.Game(OPENING.plusDays(15), "MLB", null));

        // when
        RecentForm form = RecentForm.of(season, MLB_AND_AAA);

        // then
        assertThat(form.points()).extracting(RecentForm.Point::date).containsExactly(OPENING.plusDays(20));
        assertThat(form.plateAppearances()).isEqualTo(9 * 5 + 4);
    }
}
