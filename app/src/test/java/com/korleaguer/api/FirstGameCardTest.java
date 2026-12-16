package com.korleaguer.api;

import com.korleaguer.client.MlbClient;
import com.korleaguer.client.MlbPerson;
import com.korleaguer.client.MlbScheduleGame;
import com.korleaguer.client.MlbTeam;
import com.korleaguer.client.MlbTransaction;
import com.korleaguer.client.SampleMlbClient;
import com.korleaguer.ingest.IngestService;
import com.korleaguer.support.MutableClock;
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
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;

import static com.korleaguer.client.MlbFixtures.batting;
import static com.korleaguer.client.MlbFixtures.game;
import static com.korleaguer.client.MlbFixtures.hitter;
import static com.korleaguer.client.MlbFixtures.team;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 새 시즌 경기를 아직 안 뛴 선수 카드(이슈 #588). 2026 비시즌에 받은 뒤 시계를 2027 개막 직후로 옮겨 다시 받는다.
 * 시즌을 고정하지 않아(MLB 모드) 개막일에 2027 시즌이 된다(SeasonFlipTest와 같은 방식).
 * <ul>
 *   <li>가선수(샌프란시스코): 2027 경기가 아직 없다. 첫 경기(애틀랜타전)가 지금 진행 중이다</li>
 *   <li>나선수(FA): 2026 시즌 뒤 FA를 선언했다. 2027 경기가 없다</li>
 *   <li>다선수(콜로라도): 2027 개막전을 이미 뛰었다</li>
 *   <li>라선수(샌프란시스코): 개막 전에 부상자 명단에 올랐다. 팀 첫 경기는 그가 뛸 경기가 아니다</li>
 * </ul>
 */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:first-game-card;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
        "korleaguer.season=",
        "korleaguer.data-source=mlb",
        "roster.baseball[0].name-ko=가선수",
        "roster.baseball[0].mlb-id=900001",
        "roster.baseball[1].name-ko=나선수",
        "roster.baseball[1].mlb-id=900002",
        "roster.baseball[2].name-ko=다선수",
        "roster.baseball[2].mlb-id=900003",
        "roster.baseball[3].name-ko=라선수",
        "roster.baseball[3].mlb-id=900004"
})
@AutoConfigureMockMvc
@ActiveProfiles("test")
class FirstGameCardTest {

    private static final MlbTeam SF = team(137, "San Francisco Giants");
    private static final MlbTeam COL = team(115, "Colorado Rockies");
    private static final MlbTeam ATL = team(144, "Atlanta Braves");
    private static final MlbTeam MIL = team(158, "Milwaukee Brewers");
    private static final MlbTeam LAD = team(119, "Los Angeles Dodgers");

    // 2026-11-10 12:00 KST: 비시즌, 2026 시즌을 받는다
    private static final Instant OFF_SEASON = Instant.parse("2026-11-10T03:00:00Z");
    // 2027-03-27 13:00 KST(미국 동부 3/27 00:00): 가선수 팀의 첫 경기(한국 12:05 시작)가 55분째 진행 중이다
    private static final Instant FIRST_GAME_LIVE = Instant.parse("2027-03-27T04:00:00Z");

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private IngestService ingestService;

    @Autowired
    private MutableClock clock;

    private final JsonMapper json = JsonMapper.builder().build();

    @TestConfiguration
    static class Scenario {

        @Bean
        @Primary
        MutableClock mutableClock() {
            return new MutableClock(OFF_SEASON);
        }

        @Bean
        @Primary
        MlbClient firstGameClient() {
            List<MlbScheduleGame> games = List.of(
                    game(9001, COL, SF, "2026-09-28T01:10:00Z", "R"),   // 가선수 2026 마지막 경기
                    game(9002, LAD, MIL, "2026-09-27T23:10:00Z", "R"),  // 나선수 2026 마지막 경기: 한국 9/28 08:10
                    game(9003, SF, COL, "2026-09-27T02:10:00Z", "R"),   // 다선수 2026 마지막 경기
                    game(9101, ATL, SF, "2027-03-27T03:05:00Z", "R",    // 가선수 팀 첫 경기: 진행 중
                            "Live", "I", "In Progress", 1, 0),
                    game(9102, ATL, SF, "2027-03-28T02:05:00Z", "R",    // 그다음 경기
                            "Preview", "S", "Scheduled", null, null),
                    game(9201, LAD, COL, "2027-03-26T01:10:00Z", "R"),  // 다선수 2027 개막전(끝남)
                    game(9202, LAD, COL, "2027-03-28T01:10:00Z", "R",
                            "Preview", "S", "Scheduled", null, null));
            MlbPerson na = hitter(900002, "Na Player", MIL);
            MlbPerson ra = hitter(900004, "Ra Player", SF);
            return new SampleMlbClient(SampleMlbClient.Data.empty()
                    .withPeople(List.of(hitter(900001, "Ga Player", SF), na, hitter(900003, "Da Player", COL), ra))
                    .withTransactions(List.of(
                            new MlbTransaction(1L, na, "2026-11-02", "2026-11-02", "DFA", "Declared Free Agency",
                                    "CF Na Player elected free agency.", null, MIL),
                            new MlbTransaction(2L, ra, "2027-03-20", "2027-03-20", "SC", "Status Change",
                                    "San Francisco Giants placed SS Ra Player on the 10-day injured list.", null, SF)))
                    .withSchedule(games)
                    .withHittingLogs(List.of(
                            batting(900001, SF, games.get(0), 4, 1),
                            batting(900002, MIL, games.get(1), 3, 1),
                            batting(900003, COL, games.get(2), 4, 2),
                            batting(900003, COL, games.get(5), 4, 1),
                            batting(900004, SF, games.get(0), 3, 0))));
        }
    }

    @Test
    @DisplayName("개막 직후 새 시즌 경기를 아직 안 뛴 선수 카드에는 첫 경기가, FA 카드에는 지난 시즌 마지막 경기가 온다")
    void cardsBeforeTheFirstGameOfTheSeason() throws Exception {
        // given
        ingestService.catchUp(false, false);
        clock.set(FIRST_GAME_LIVE);
        ingestService.catchUp(false, false);

        // when
        JsonNode my = get("/api/my?ids=1,2,3,4&days=7");

        // then
        assertThat(my.get("season").asInt()).isEqualTo(2027);
        JsonNode ga = my.get("players").get(0);
        JsonNode na = my.get("players").get(1);
        JsonNode da = my.get("players").get(2);
        JsonNode ra = my.get("players").get(3);

        // 진행 중인 첫 경기를 첫 경기로 둔다(다음 날 경기 9102가 아니다)
        JsonNode first = ga.get("firstGame");
        assertThat(first.get("gamePk").asLong()).isEqualTo(9101);
        assertThat(first.get("opponentAbbr").asString()).isEqualTo("ATL");
        assertThat(first.get("home").asBoolean()).isTrue();
        // 카드 줄은 지난 시즌 마지막 경기다(그래서 홈이 첫 경기를 대신 보인다)
        assertThat(ga.get("games").get(0).get("gameId").asLong()).isEqualTo(9001);

        // FA는 첫 경기가 없고, 마지막 경기는 지난 시즌 마지막 경기(한국 날짜)다
        assertThat(na.get("status").get("kind").asString()).isEqualTo("FA");
        assertThat(na.get("status").get("lastGameDate").asString()).isEqualTo("2026-09-28");
        assertThat(na.get("status").get("lastGameLevel").asString()).isEqualTo("MLB");
        assertThat(na.get("firstGame").isNull()).isTrue();

        // 이번 시즌 경기를 이미 뛰었으면 첫 경기가 없다
        assertThat(da.get("firstGame").isNull()).isTrue();
        assertThat(da.get("games").get(0).get("gameId").asLong()).isEqualTo(9201);

        // 부상자 명단 선수는 팀 첫 경기를 뛰지 않으니 첫 경기가 없다(홈은 '부상자 명단'을 보인다)
        assertThat(ra.get("status").get("kind").asString()).isEqualTo("IL");
        assertThat(ra.get("firstGame").isNull()).isTrue();
    }

    private JsonNode get(String url) throws Exception {
        String body = mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get(url))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        return json.readTree(body);
    }
}
