package com.korleaguer.api.season;

import com.korleaguer.domain.Pitching;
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

/** 시즌 중 홈 층 줄의 투수 최근 폼: 10등판 창 ERA+ 점 20개, 최근 10등판 평균자책점·아웃, 그 앞 10등판 평균자책점 */
class PitchingFormTest {

    /** 리그 평균자책점 4.20 */
    private static final LeagueEnv LEAGUE = new LeagueEnv(0.314, 0.117, 4.2);
    private static final Function<String, LeagueEnv> MLB_AND_AAA = Map.of("MLB", LEAGUE, "AAA", LEAGUE)::get;
    private static final LocalDate OPENING = LocalDate.of(2026, 3, 26);

    private static Pitching line(int outs, int earnedRuns) {
        return PitchingLine.outs(outs).runsAllowed(earnedRuns).earnedRuns(earnedRuns).build();
    }

    /** 3이닝 1자책: 평균자책점 3.00 → ERA+ 140.0 */
    private static Pitching good() {
        return line(9, 1);
    }

    /** 1이닝 3자책: 평균자책점 27.00 → ERA+ 15.6 */
    private static Pitching bad() {
        return line(3, 3);
    }

    /** 개막일부터 하루에 한 등판씩 */
    private static List<PitchingForm.Game> games(int count, String stage, Pitching pitching, int startDay) {
        List<PitchingForm.Game> out = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            out.add(new PitchingForm.Game(OPENING.plusDays(startDay + i), stage, pitching));
        }
        return out;
    }

    @ParameterizedTest(name = "{0}등판이면 폼이 있나: {1}")
    @CsvSource({"9, false", "10, true"})
    @DisplayName("이번 시즌 등판이 10번보다 적으면 폼이 없다")
    void needsTenAppearances(int count, boolean present) {
        // given
        List<PitchingForm.Game> season = games(count, "MLB", good(), 0);

        // when
        PitchingForm form = PitchingForm.of(season, MLB_AND_AAA);

        // then
        assertThat(form != null).isEqualTo(present);
    }

    @Test
    @DisplayName("10번 등판하면 점이 하나이고, 그 점은 그 10등판의 ERA+다")
    void tenAppearancesMakeOnePoint() {
        // given
        List<PitchingForm.Game> season = games(10, "MLB", good(), 0);

        // when
        PitchingForm form = PitchingForm.of(season, MLB_AND_AAA);

        // then
        assertThat(form.points()).containsExactly(new PitchingForm.Point(OPENING.plusDays(9), 140.0));
        assertThat(form.era()).isEqualTo(3.0);
        assertThat(form.outs()).isEqualTo(90);
        assertThat(form.previousEra()).isNull();
    }

    @Test
    @DisplayName("10등판 무자책이면 ERA+는 상한 300이다")
    void scorelessIsCapped() {
        // given
        List<PitchingForm.Game> season = games(10, "MLB", line(3, 0), 0);

        // when
        PitchingForm form = PitchingForm.of(season, MLB_AND_AAA);

        // then
        assertThat(form.points()).extracting(PitchingForm.Point::eraPlus).containsExactly(300.0);
        assertThat(form.era()).isEqualTo(0.0);
    }

    @Test
    @DisplayName("등판이 많으면 마지막 20등판만 점이 되고, 그 앞 10등판 평균자책점을 함께 낸다")
    void keepsLastTwentyPointsAndPreviousEra() {
        // given
        // 15등판 부진 뒤 15등판 호투: 첫 점(11번째 등판까지 10등판)은 부진뿐이라 15.6, 마지막 점은 호투뿐이라 140.0
        List<PitchingForm.Game> season = new ArrayList<>(games(15, "MLB", bad(), 0));
        season.addAll(games(15, "MLB", good(), 15));

        // when
        PitchingForm form = PitchingForm.of(season, MLB_AND_AAA);

        // then
        assertThat(form.points()).hasSize(20);
        assertThat(form.points().getFirst()).isEqualTo(new PitchingForm.Point(OPENING.plusDays(10), 15.6));
        assertThat(form.points().getLast()).isEqualTo(new PitchingForm.Point(OPENING.plusDays(29), 140.0));
        // 앞 10등판(11~20번째) = 부진 5 + 호투 5: 자책 20, 아웃 60 → 9.00
        assertThat(form.previousEra()).isEqualTo(9.0);
    }

    @ParameterizedTest(name = "{0}등판이면 10등판 전 평균자책점이 있나: {1}")
    @CsvSource({"19, false", "20, true"})
    @DisplayName("최근 10등판 앞에 10등판이 더 있어야 10등판 전 평균자책점을 낸다")
    void previousEraNeedsTwentyAppearances(int count, boolean present) {
        // given
        List<PitchingForm.Game> season = games(count, "MLB", good(), 0);

        // when
        PitchingForm form = PitchingForm.of(season, MLB_AND_AAA);

        // then
        assertThat(form.previousEra() != null).isEqualTo(present);
    }

    @Test
    @DisplayName("한 단계에서 아웃 없이 자책만 한 10등판 창은 ERA+를 잴 수 없어 점을 뺀다")
    void stageWithOnlyRunsDropsThePoint() {
        // given
        // 메이저 9등판(3이닝 1자책) + 트리플A 재활 1등판(아웃 없이 4자책): 트리플A 단계를 건너뛰면 점이 좋게만 나온다
        List<PitchingForm.Game> season = new ArrayList<>(games(9, "MLB", good(), 0));
        season.add(new PitchingForm.Game(OPENING.plusDays(9), "AAA", line(0, 4)));

        // when
        PitchingForm form = PitchingForm.of(season, MLB_AND_AAA);

        // then
        assertThat(form.points()).isEmpty();
        assertThat(form.era()).isEqualTo(4.33);
    }

    @Test
    @DisplayName("10등판이 메이저와 트리플A에 걸치면 단계마다 잰 값을 아웃 수로 가중 평균한다")
    void mixedStagesAreWeightedByOuts() {
        // given
        // 메이저 5등판 부진(15아웃, 15.6) + 트리플A 5등판 호투(45아웃, 140.0) → (15.6×15 + 140×45) ÷ 60 = 108.9
        List<PitchingForm.Game> season = new ArrayList<>(games(5, "MLB", bad(), 0));
        season.addAll(games(5, "AAA", good(), 5));

        // when
        PitchingForm form = PitchingForm.of(season, MLB_AND_AAA);

        // then
        assertThat(form.points()).extracting(PitchingForm.Point::eraPlus).containsExactly(108.9);
    }

    @Test
    @DisplayName("리그 평균을 모르는 단계가 든 10등판은 점을 빼지만 평균자책점은 낸다")
    void unknownLeagueDropsThePoint() {
        // given
        List<PitchingForm.Game> season = new ArrayList<>(games(1, "AA", good(), 0));
        season.addAll(games(10, "MLB", good(), 1));

        // when
        PitchingForm form = PitchingForm.of(season, MLB_AND_AAA);

        // then
        assertThat(form.points()).containsExactly(new PitchingForm.Point(OPENING.plusDays(10), 140.0));
        assertThat(form.era()).isEqualTo(3.0);
    }

    @Test
    @DisplayName("아웃 없이 자책한 등판도 한 등판으로 세고 자책점을 평균자책점에 넣는다")
    void appearanceWithoutOutsCounts() {
        // given
        // 호투 9등판(81아웃, 9자책) + 아웃 없이 2자책 → 11 × 27 ÷ 81 = 3.67
        List<PitchingForm.Game> season = new ArrayList<>(games(9, "MLB", good(), 0));
        season.add(new PitchingForm.Game(OPENING.plusDays(9), "MLB", line(0, 2)));

        // when
        PitchingForm form = PitchingForm.of(season, MLB_AND_AAA);

        // then
        assertThat(form.era()).isEqualTo(3.67);
        assertThat(form.outs()).isEqualTo(81);
    }

    @Test
    @DisplayName("등판은 날짜순으로 잇고 투구 기록이 없는 경기는 세지 않는다")
    void sortsByDateAndSkipsGamesWithoutPitching() {
        // given
        List<PitchingForm.Game> season = new ArrayList<>();
        season.add(new PitchingForm.Game(OPENING.plusDays(20), "MLB", bad()));
        season.addAll(games(9, "MLB", good(), 0));
        season.add(new PitchingForm.Game(OPENING.plusDays(15), "MLB", null));

        // when
        PitchingForm form = PitchingForm.of(season, MLB_AND_AAA);

        // then
        assertThat(form.points()).extracting(PitchingForm.Point::date).containsExactly(OPENING.plusDays(20));
        assertThat(form.outs()).isEqualTo(9 * 9 + 3);
    }
}
