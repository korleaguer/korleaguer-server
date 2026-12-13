package com.korleaguer.api.player;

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

import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;

/** 샘플 모드 선수 페이지의 '팀' 칸(이슈 #575). 값은 시작할 때 수집이 받은 샘플 순위표·팀 타자 기록이다 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class TeamSectionApiTest {

    @Autowired
    private MockMvc mockMvc;

    @TestConfiguration
    static class FixedClock {
        @Bean
        @Primary
        Clock fixedClock() {
            return Clock.fixed(Instant.parse("2026-11-01T11:00:00Z"), ZoneOffset.UTC);
        }
    }

    @Test
    @DisplayName("타자 페이지가 소속 팀 순위, 팀 타자 중 순위, 지구 순위표를 준다")
    void hitterHasTeamSection() throws Exception {
        // when // then: 샘플 팀 타자는 우리 선수 + 지어낸 동료 8명
        mockMvc.perform(get("/api/players/1"))
                .andExpect(jsonPath("$.team.teamAbbr").value("SF"))
                .andExpect(jsonPath("$.team.teamKo").value("샌프란시스코"))
                .andExpect(jsonPath("$.team.season").value(2026))
                .andExpect(jsonPath("$.team.standing.divisionKo").value("내셔널리그 서부"))
                .andExpect(jsonPath("$.team.standing.divisionRank").value(1))
                .andExpect(jsonPath("$.team.standing.wildCardRank").doesNotExist())
                .andExpect(jsonPath("$.team.ranks.hitters").value(9))
                .andExpect(jsonPath("$.team.ranks.hits.value").value(149))
                .andExpect(jsonPath("$.team.ranks.hits.rank").value(1))
                .andExpect(jsonPath("$.team.joined").doesNotExist())
                // 비시즌(마지막 경기 9월 27일): 최근 경기 결과가 없다
                .andExpect(jsonPath("$.team.lastTen", hasSize(0)))
                .andExpect(jsonPath("$.team.division", hasSize(5)))
                .andExpect(jsonPath("$.team.division[0].mine").value(true))
                .andExpect(jsonPath("$.team.division[3].teamAbbr").value("LAD"));
    }

    @Test
    @DisplayName("투수 페이지는 팀 순위는 주고 팀 타자 중 순위는 주지 않는다")
    void pitcherHasNoTeamRanks() throws Exception {
        // when // then
        mockMvc.perform(get("/api/players/5"))
                .andExpect(jsonPath("$.team.teamAbbr").value("MIN"))
                .andExpect(jsonPath("$.team.standing.wildCardGamesBack").value(0.5))
                .andExpect(jsonPath("$.team.ranks").doesNotExist());
    }
}
