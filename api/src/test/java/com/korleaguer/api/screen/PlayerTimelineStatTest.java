package com.korleaguer.api.screen;

import com.korleaguer.api.season.SeasonReport;
import com.korleaguer.api.season.SeasonReports;
import com.korleaguer.api.season.SeasonReports.GameDay;
import com.korleaguer.domain.Level;
import com.korleaguer.domain.Pitching;
import com.korleaguer.domain.Role;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** 연표 시즌 숫자 한 줄(PlayerTimelineService.stat)의 마이너 단계 이름 */
class PlayerTimelineStatTest {

    private static final LocalDate OPENING = LocalDate.of(2026, 3, 25);
    private static final LocalDate LAST_DAY = LocalDate.of(2026, 9, 27);
    private static final String UNKNOWN_LEVEL = "-";
    /** 아웃 수가 기록되지 않은 등판(앞에 붙인다) */
    private static final String UNKNOWN_OUTS = "?";

    @ParameterizedTest(name = "등판 단계 {0} → {1}")
    @DisplayName("마이너 숫자의 단계 이름은 한 단계면 그 이름, 여러 단계가 섞이면 많이 뛴 단계가 있어도 '마이너'이고 성적표 숫자 칸과 같다")
    @CsvSource({
            "'AAA AAA AAA AAA AAA AAA AAA AAA AAA AAA', 트리플A",
            "'AA AA AA AA AA AA AA AA AA AA', 더블A",
            // 트리플A가 아홉 경기라도 더블A 한 경기가 섞이면 두 단계를 더한 숫자다
            "'AA AAA AAA AAA AAA AAA AAA AAA AAA AAA', 마이너",
            // 단계를 모르는 경기도 다른 단계로 센다
            "'- AAA AAA AAA AAA AAA AAA AAA AAA AAA', 마이너",
            // 아웃 수가 없어 숫자에 안 들어간 더블A 등판도 성적표 숫자 칸처럼 단계를 섞는다
            "'?AA AAA AAA AAA AAA AAA AAA AAA AAA AAA', 마이너"
    })
    void minorLevelNameFollowsSingleLevelRule(String levels, String expected) {
        // given
        List<GameDay> minors = new ArrayList<>();
        String[] each = levels.split(" ");
        for (int i = 0; i < each.length; i++) {
            boolean outsKnown = !each[i].startsWith(UNKNOWN_OUTS);
            String code = outsKnown ? each[i] : each[i].substring(UNKNOWN_OUTS.length());
            String level = code.equals(UNKNOWN_LEVEL) ? null : code;
            minors.add(relief(LocalDate.of(2026, 5, 1).plusDays(i * 5L), level, outsKnown ? 6 : null));
        }
        // 메이저 공식 기록이 없으면(null) 성적표가 메이저 경기로 대신 센다. 메이저 경기도 없어 마이너 숫자가 된다
        SeasonReports.Input input = new SeasonReports.Input(808970, Role.PITCHER, 2026, OPENING, LAST_DAY, false,
                null, List.of(), List.of(), minors, List.of());
        SeasonReport report = SeasonReports.build(input).report();

        // when
        PlayerTimelineResponse.Stat stat = PlayerTimelineService.stat(input, report);

        // then
        assertThat(stat.level()).isEqualTo(Level.MINORS);
        assertThat(stat.levelKo()).isEqualTo(expected);
        assertThat(stat.levelKo()).isEqualTo(report.statLevelKo());
    }

    /** 마이너 구원 등판 한 번: 1자책. outs가 null이면 아웃 수가 기록되지 않은 등판 */
    private static GameDay relief(LocalDate date, String level, Integer outs) {
        int hitsAllowed = 2;
        int runsAllowed = 1;
        int earnedRuns = 1;
        int walksAllowed = 0;
        int strikeouts = 2;
        int homeRunsAllowed = 0;
        int pitchCount = 30;
        int wins = 0;
        int losses = 0;
        int saves = 0;
        Pitching line = new Pitching(outs, hitsAllowed, runsAllowed, earnedRuns, walksAllowed, strikeouts,
                homeRunsAllowed, pitchCount, wins, losses, saves);
        boolean started = false;
        Boolean teamWon = null;
        return new GameDay(date, level, null, null, null, line, started, teamWon);
    }
}
