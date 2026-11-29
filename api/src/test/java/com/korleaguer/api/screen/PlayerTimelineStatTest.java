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
import java.util.Arrays;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** 연표 시즌 숫자 한 줄(PlayerTimelineService.stat)의 마이너 단계 이름 */
class PlayerTimelineStatTest {

    private static final LocalDate OPENING = LocalDate.of(2026, 3, 25);
    private static final LocalDate LAST_DAY = LocalDate.of(2026, 9, 27);

    @ParameterizedTest(name = "등판 단계 {0} → {1}")
    @DisplayName("마이너 숫자의 단계 이름은 한 단계면 그 이름이고, 여러 단계가 섞이면 많이 뛴 단계가 있어도 '마이너'다")
    @CsvSource({
            "'AAA AAA AAA AAA AAA AAA AAA AAA AAA AAA', 트리플A",
            "'AA AA AA AA AA AA AA AA AA AA', 더블A",
            // 트리플A가 아홉 경기라도 더블A 한 경기가 섞이면 두 단계를 더한 숫자다
            "'AA AAA AAA AAA AAA AAA AAA AAA AAA AAA', 마이너",
            // 단계를 모르는 경기(-)도 다른 단계로 센다(성적표 숫자 칸과 같은 규칙)
            "'- AAA AAA AAA AAA AAA AAA AAA AAA AAA', 마이너"
    })
    void minorLevelNameFollowsSingleLevelRule(String levels, String expected) {
        // given
        List<GameDay> minors = new ArrayList<>();
        List<String> each = Arrays.asList(levels.split(" "));
        for (int i = 0; i < each.size(); i++) {
            String level = each.get(i).equals("-") ? null : each.get(i);
            minors.add(relief(LocalDate.of(2026, 5, 1).plusDays(i * 5L), level));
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
    }

    /** 마이너 구원 등판 한 번: 2이닝(아웃 6개) 1자책 */
    private static GameDay relief(LocalDate date, String level) {
        int outs = 6;
        int earnedRuns = 1;
        Pitching line = new Pitching(outs, 2, earnedRuns, earnedRuns, 0, 2, 0, 30, 0, 0, 0);
        return new GameDay(date, level, null, null, null, line, false, null);
    }
}
