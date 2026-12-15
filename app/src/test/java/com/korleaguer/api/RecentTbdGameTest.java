package com.korleaguer.api;

import com.korleaguer.domain.Game;
import com.korleaguer.domain.GameRepository;
import com.korleaguer.domain.SeasonType;
import com.korleaguer.domain.TeamRepository;
import com.korleaguer.support.GameStatus;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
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
import java.time.LocalDate;
import java.time.ZoneOffset;

import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;

/**
 * 홈 최근 경기에 시각 미정 경기를 넣지 않는다(이슈 #586). 열리지 않은 포스트시즌 경기처럼 시각 미정으로 남은 경기 전 경기가
 * 어림한 시각(공식 날짜 다음 날 한국 12:00) 때문에 최근 24시간 안에 들어와도, 방금 끝난 경기를 밀어내지 않는다.
 */
// 공용 테스트 DB를 쓰지 않는다: 시험 경기를 넣고 시즌 중 시각으로 띄운다(RecentWindowTest와 같은 까닭)
@SpringBootTest(properties =
        "spring.datasource.url=jdbc:h2:mem:recent-tbd-test;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1")
@AutoConfigureMockMvc
@ActiveProfiles("test")
class RecentTbdGameTest {

    private static final long TBD_GAME_PK = 990587L;
    private static final long GIANTS = 137L;
    private static final long ROCKIES = 115L;

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private GameRepository games;

    @Autowired
    private TeamRepository teams;

    // 2026-09-27 13:00 KST. 24시간 안에 각 선수의 9월 27일(KST) 경기가 하나씩 있다.
    @TestConfiguration
    static class FixedClock {
        @Bean
        @Primary
        Clock fixedClock() {
            return Clock.fixed(Instant.parse("2026-09-27T04:00:00Z"), ZoneOffset.UTC);
        }
    }

    @BeforeEach
    void setUp() {
        // 샌프란시스코의 미국 9월 26일 시각 미정 경기. 어림한 시각은 한국 9월 27일 12:00으로,
        // 이정후가 뛴 그날 경기(한국 9월 27일 05:05)보다 늦다
        Game tbd = new Game(TBD_GAME_PK);
        tbd.update(2026, SeasonType.REGULAR.stored(), Game.assumedStartTime(LocalDate.of(2026, 9, 26)),
                teams.findById(GIANTS).orElseThrow(), teams.findById(ROCKIES).orElseThrow(), null, null,
                GameStatus.SCHEDULED.value(), "Oracle Park");
        tbd.updateStartTimeTbd(true);
        games.save(tbd);
    }

    @AfterEach
    void tearDown() {
        games.deleteById(TBD_GAME_PK);
    }

    @Test
    @DisplayName("최근 24시간 안에 시각 미정 경기가 있어도 홈 최근 경기는 그 선수가 뛴 끝난 경기를 보인다")
    void tbdGameDoesNotPushOutFinishedGame() throws Exception {
        // when // then
        mockMvc.perform(get("/api/home"))
                .andExpect(jsonPath("$.recent.isFallback").value(false))
                .andExpect(jsonPath("$.recent.lines", hasSize(6)))
                .andExpect(jsonPath("$.recent.lines[?(@.nameKo=='이정후')].gameStatus", contains("final")))
                .andExpect(jsonPath("$.recent.lines[?(@.startTimeTbd==true)]").isEmpty());
    }
}
