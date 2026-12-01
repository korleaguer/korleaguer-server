package com.korleaguer.api.season;

import com.korleaguer.domain.Appearance;
import com.korleaguer.domain.Game;
import com.korleaguer.domain.Pitching;
import com.korleaguer.domain.Player;
import com.korleaguer.domain.Team;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class SeasonStatsTest {

    @Test
    @DisplayName("아웃 수를 모르는 등판의 자책점은 평균자책점에 넣지 않는다")
    void eraIgnoresGamesWithUnknownOuts() {
        // given
        Player player = new Player("고우석");
        ReflectionTestUtils.setField(player, "id", 5L);
        Team team = new Team(142L);
        team.update("MIN", "Minnesota Twins");

        Appearance known = pitched(player, team, 1L, PitchingLine.outs(3).hitsAllowed(1).strikeouts(2)
                .pitchCount(15).saves(1).build());
        // 아웃 수를 모르는 경기의 자책점 2점은 평균자책점에 넣지 않는다.
        Appearance unknownOuts = pitched(player, team, 2L, PitchingLine.outsUnknown().hitsAllowed(2).runsAllowed(2)
                .earnedRuns(2).walksAllowed(1).pitchCount(21).losses(1).build());

        // when
        PitcherSeason season = SeasonStats.pitcher(player, null, null, team, List.of(known, unknownOuts), 0);

        // then
        assertThat(season.games()).isEqualTo(2);
        assertThat(season.outs()).isEqualTo(3);
        assertThat(season.era()).isEqualTo(0.0);
        assertThat(season.losses()).isEqualTo(1);
        assertThat(season.teamAbbr()).isEqualTo("MIN");
    }

    private static Appearance pitched(Player player, Team team, long gameId, Pitching pitching) {
        Appearance appearance = new Appearance(player, new Game(gameId));
        appearance.update(team, null, pitching);
        return appearance;
    }
}
