package com.korleaguer.api;

import com.korleaguer.client.MlbClient;
import com.korleaguer.client.MlbPerson;
import com.korleaguer.client.MlbScheduleGame;
import com.korleaguer.client.MlbTeam;
import com.korleaguer.client.MlbTransaction;
import com.korleaguer.client.SampleMlbClient;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;

import static com.korleaguer.client.MlbFixtures.batting;
import static com.korleaguer.client.MlbFixtures.game;
import static com.korleaguer.client.MlbFixtures.hitter;
import static com.korleaguer.client.MlbFixtures.team;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 시즌 중 본인 경기가 끊긴 선수의 내 선수 카드 기간. 지금은 2026-08-20 12:00 KST다.
 * 이정후와 김하성은 같은 팀에서 8월 1일과 8월 5일(미국 날짜)에 뛰고, 팀은 8월 18일에도 경기했다(둘 다 결장).
 * 이정후만 8월 6일 10일짜리 부상자 명단에 올랐다.
 * <ul>
 *   <li>부상자 명단이 아닌 김하성은 팀이 최근 7일 안에 경기했으니 최근 7일(8/14 ~ 8/20)과 결장을 그대로 보인다.</li>
 *   <li>부상자 명단인 이정후는 그 대신 마지막 출전의 한국 날짜(8/6)까지 7일을 보인다.</li>
 * </ul>
 */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:my-players-absence;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
        "roster.baseball[0].name-ko=이정후",
        "roster.baseball[0].mlb-id=808982",
        "roster.baseball[1].name-ko=김하성",
        "roster.baseball[1].mlb-id=673490"
})
@AutoConfigureMockMvc
@ActiveProfiles("test")
class MyPlayersAbsencePeriodTest {

    @Autowired
    private MockMvc mockMvc;

    @TestConfiguration
    static class Scenario {

        @Bean
        @Primary
        Clock fixedClock() {
            return Clock.fixed(Instant.parse("2026-08-20T03:00:00Z"), ZoneOffset.UTC);
        }

        @Bean
        @Primary
        MlbClient injuredClient() {
            MlbTeam sf = team(137, "San Francisco Giants");
            MlbTeam col = team(115, "Colorado Rockies");
            List<MlbScheduleGame> games = List.of(
                    game(9201, col, sf, "2026-08-01T20:05:00Z", "R"),
                    game(9202, col, sf, "2026-08-05T23:05:00Z", "R"),
                    game(9203, col, sf, "2026-08-18T20:05:00Z", "R"));
            MlbPerson lee = hitter(808982, "Jung Hoo Lee", sf);
            return new SampleMlbClient(SampleMlbClient.Data.empty()
                    .withPeople(List.of(lee, hitter(673490, "Ha-Seong Kim", sf)))
                    .withTransactions(List.of(
                            new MlbTransaction(1L, lee, "2026-08-06", "2026-08-06", "SC", "Status Change",
                                    "San Francisco Giants placed CF Jung Hoo Lee on the 10-day injured list.", null, sf)))
                    .withSchedule(games)
                    .withHittingLogs(List.of(
                            batting(808982, sf, games.get(0), 4, 2),
                            batting(808982, sf, games.get(1), 4, 1),
                            batting(673490, sf, games.get(0), 3, 1),
                            batting(673490, sf, games.get(1), 3, 0))));
        }
    }

    @Test
    @DisplayName("부상자 명단 선수 카드는 팀이 경기 중이어도 다치기 전 마지막 출전일까지의 기록을 보인다")
    void injuredCardEndsAtLastAppearance() throws Exception {
        // when // then
        // 8월 5일 23:05 UTC 경기는 한국 날짜로 8월 6일이다. 그날까지 7일(7/31 ~ 8/6)에 두 경기가 모두 든다.
        mockMvc.perform(get("/api/my").param("ids", "1").param("days", "7"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.players[0].status.kind").value("IL"))
                .andExpect(jsonPath("$.players[0].basis").value("BEFORE_INJURY"))
                .andExpect(jsonPath("$.players[0].fromKst").value("2026-07-31"))
                .andExpect(jsonPath("$.players[0].toKst").value("2026-08-06"))
                .andExpect(jsonPath("$.players[0].isFallback").value(true))
                .andExpect(jsonPath("$.players[0].hitting.games").value(2))
                .andExpect(jsonPath("$.players[0].hitting.hits").value(3));
    }

    @Test
    @DisplayName("부상자 명단이 아닌데 본인만 경기에 빠진 선수 카드는 팀이 경기한 최근 기간과 결장을 그대로 보인다")
    void benchedCardKeepsRecentPeriod() throws Exception {
        // when // then
        // 8월 18일 20:05 UTC 경기는 한국 날짜로 8월 19일이라 최근 7일(8/14 ~ 8/20)에 든다.
        mockMvc.perform(get("/api/my").param("ids", "2").param("days", "7"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.players[0].status").doesNotExist())
                .andExpect(jsonPath("$.players[0].basis").value("RECENT"))
                .andExpect(jsonPath("$.players[0].fromKst").value("2026-08-14"))
                .andExpect(jsonPath("$.players[0].toKst").value("2026-08-20"))
                .andExpect(jsonPath("$.players[0].isFallback").value(false))
                .andExpect(jsonPath("$.players[0].games.length()").value(1))
                .andExpect(jsonPath("$.players[0].games[0].played").value(false));
    }
}
