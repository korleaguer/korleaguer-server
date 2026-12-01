package com.korleaguer.api.season;

import com.korleaguer.domain.Batting;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.assertj.core.api.Assertions.assertThat;

class RankingMinimumsTest {

    @Test
    @DisplayName("162경기를 치르면 순위 기준이 81타석과 32⅔이닝이다")
    void fullSeasonNeedsHalfPlateAppearancePerGameAndFifthInningPerGame() {
        // when
        RankingMinimums full = RankingMinimums.of(162);

        // then
        assertThat(full.minPlateAppearances()).isEqualTo(81);
        assertThat(full.minOuts()).isEqualTo(98);          // 97.2를 올림
        assertThat(full.minInningsText()).isEqualTo("32⅔");
    }

    @Test
    @DisplayName("0경기와 10경기에는 순위 기준이 최소값인 10타석과 15아웃이다")
    void earlySeasonUsesFloor() {
        // when // then
        // 시즌 초에는 경기 수 비율보다 최소값(10타석, 15아웃)이 크다.
        assertThat(RankingMinimums.of(0).minPlateAppearances()).isEqualTo(10);
        assertThat(RankingMinimums.of(0).minOuts()).isEqualTo(15);
        assertThat(RankingMinimums.of(10).minPlateAppearances()).isEqualTo(10);
        assertThat(RankingMinimums.of(10).minOuts()).isEqualTo(15);
    }

    @Test
    @DisplayName("순위 기준은 소수 오차 없이 올려 40경기면 24아웃, 25경기면 13타석이다")
    void roundsUpWithoutFloatingPointError() {
        // when // then
        // 40 × 0.6을 소수로 계산하면 24.000…04라 올림이 25가 된다. 정수로 올림해서 24다.
        assertThat(RankingMinimums.of(40).minOuts()).isEqualTo(24);
        assertThat(RankingMinimums.of(25).minPlateAppearances()).isEqualTo(13);
    }

    @ParameterizedTest(name = "{0}경기를 치렀을 때 {1}타석인 타자는 순위에 {2}", quoteTextArguments = false)
    @CsvSource({
            // 162경기면 기준이 81타석이다
            "162, 81, 든다",
            "162, 80, 못 든다",
            // 20경기까지는 최소값 10타석이 기준이다(20 × 0.5 = 10)
            "20, 10, 든다",
            "20, 9, 못 든다",
            // 21경기부터는 경기 수 비율(21 × 0.5 = 10.5를 올림)이 최소값보다 커서 11타석이 기준이다
            "21, 11, 든다",
            "21, 10, 못 든다"
    })
    @DisplayName("타자는 기준 타석을 채우면 순위에 들고 하나 모자라면 빠진다")
    void hitterQualifiesFromTheMinimumPlateAppearances(int teamGames, int plateAppearances, String result) {
        // given
        RankingMinimums minimums = RankingMinimums.of(teamGames);
        HitterSeason hitter = hitterWithPlateAppearances(plateAppearances);

        // when
        boolean qualifies = minimums.qualifies(hitter);

        // then
        assertThat(qualifies).isEqualTo(result.equals("든다"));
    }

    @ParameterizedTest(name = "{0}경기를 치렀을 때 {1}아웃을 잡은 투수는 순위에 {2}", quoteTextArguments = false)
    @CsvSource({
            // 162경기면 기준이 98아웃(32⅔이닝)이다
            "162, 98, 든다",
            "162, 97, 못 든다",
            // 25경기까지는 최소값 15아웃이 기준이다(25 × 0.6 = 15)
            "25, 15, 든다",
            "25, 14, 못 든다",
            // 26경기부터는 경기 수 비율(26 × 0.6 = 15.6을 올림)이 최소값보다 커서 16아웃이 기준이다
            "26, 16, 든다",
            "26, 15, 못 든다"
    })
    @DisplayName("투수는 기준 아웃을 채우면 순위에 들고 하나 모자라면 빠진다")
    void pitcherQualifiesFromTheMinimumOuts(int teamGames, int outs, String result) {
        // given
        RankingMinimums minimums = RankingMinimums.of(teamGames);
        PitcherSeason pitcher = pitcherWithOuts(outs);

        // when
        boolean qualifies = minimums.qualifies(pitcher);

        // then
        assertThat(qualifies).isEqualTo(result.equals("든다"));
    }

    @Test
    @DisplayName("타석은 받은 값을 쓰고, 없으면 타수·볼넷·몸에 맞는 공·희생플라이로 계산한다")
    void plateAppearancesFallBackToComputedValue() {
        // given
        // 희생번트 1이 더해진 타석 6: 다른 칸에서 계산한 5가 아니라 준 값을 쓴다
        Batting known = BattingLine.atBats(4).hits(1).walks(1).strikeouts(1).plateAppearances(6).build();
        // 타석이 비어 있으면 타수 3 + 볼넷 1 + 몸에 맞는 공 1 + 희생플라이 1
        Batting unknown = BattingLine.atBats(3).hits(1).rbi(1).walks(1).hitByPitch(1).sacFlies(1).withoutTotals().build();

        // when // then
        assertThat(known.plateAppearancesOrComputed()).isEqualTo(6);
        assertThat(unknown.plateAppearancesOrComputed()).isEqualTo(6);
    }

    /** 순위 기준은 타석만 본다. 나머지 칸은 기준과 상관없는 값이다. */
    private static HitterSeason hitterWithPlateAppearances(int plateAppearances) {
        return new HitterSeason(1L, "타자", null, null, null, null,
                /* games */ 30, /* minorGames */ 0, /* mainlyMinors */ false,
                plateAppearances, /* atBats */ 0, /* hits */ 0, /* doubles */ 0, /* homeRuns */ 0, /* rbi */ 0,
                /* walks */ 0, /* strikeouts */ 0, /* stolenBases */ 0,
                /* avg */ null, /* obp */ null, /* slg */ null, /* ops */ null, /* levelKo */ null);
    }

    /** 순위 기준은 아웃만 본다. 나머지 칸은 기준과 상관없는 값이다. */
    private static PitcherSeason pitcherWithOuts(int outs) {
        return new PitcherSeason(2L, "투수", null, null, null, null,
                /* games */ 30, /* minorGames */ 0, /* mainlyMinors */ false,
                outs, /* inningsText */ "", /* era */ null,
                /* wins */ 0, /* losses */ 0, /* saves */ 0, /* strikeouts */ 0, /* walks */ 0, /* hitsAllowed */ 0,
                /* levelKo */ null);
    }
}
