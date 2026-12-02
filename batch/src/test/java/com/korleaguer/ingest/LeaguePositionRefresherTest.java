package com.korleaguer.ingest;

import com.korleaguer.client.MlbSeasonSplit;
import com.korleaguer.client.MlbTeam;
import com.korleaguer.domain.Role;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** 지난 시즌 표에 쓸 시즌별 합계: 여러 팀에서 뛴 시즌은 합친 줄을 쓰고, 합친 줄이 없으면 개수만 더한다. */
class LeaguePositionRefresherTest {

    private static final MlbTeam TAMPA = new MlbTeam(139L, "Tampa Bay Rays", null, null, null);
    private static final MlbTeam ATLANTA = new MlbTeam(144L, "Atlanta Braves", null, null, null);

    @Test
    @DisplayName("시즌 중 옮긴 선수는 합친 성적을 쓰고 합친 줄이 없으면 개수만 더한다")
    void tradedSeasonUsesTheCombinedLineAndTeamsInOrder() {
        // when
        var totals = LeaguePositionRefresher.careerTotals(List.of(
                hitting("2025", null, TAMPA, 24, 93, ".214"), hitting("2025", null, ATLANTA, 24, 98, ".253"),
                hitting("2025", 2, null, 48, 191, ".234"), hitting("2024", null, TAMPA, 10, 30, null)), Role.HITTER);

        // then
        assertThat(totals.get(2025).teamIds()).containsExactly(139L, 144L);
        assertThat(totals.get(2025).games()).isEqualTo(48);
        assertThat(totals.get(2025).plateAppearances()).isEqualTo(191);
        assertThat(totals.get(2025).battingAvg()).isEqualTo(0.234);
        assertThat(totals.get(2024).battingAvg()).isNull();

        // when
        // 합친 줄이 없으면 개수만 더하고 비율은 모른다
        var summed = LeaguePositionRefresher.careerTotals(List.of(
                hitting("2025", null, TAMPA, 24, 93, ".214"), hitting("2025", null, ATLANTA, 24, 98, ".253")),
                Role.HITTER);

        // then
        assertThat(summed.get(2025).plateAppearances()).isEqualTo(191);
        assertThat(summed.get(2025).battingAvg()).isNull();
    }

    private static MlbSeasonSplit hitting(String season, Integer numTeams, MlbTeam team, int games,
                                          int plateAppearances, String avg) {
        return new MlbSeasonSplit(season, numTeams, team, null, null, new MlbSeasonSplit.Stat(plateAppearances, null,
                null, null, null, null, games, null, null, null, null, avg, null, null, null, null, null, null, null));
    }
}
