package com.korleaguer.api;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * GET /actuator/metrics: 장애 때 서버 안에서 숫자(캐시 적중, DB 커넥션 대기)를 보는 곳.
 * API 포트는 도커 망 밖으로 열려 있지 않다. 톰캣 지표는 실제 톰캣이 떠야 생겨서 여기서는 보지 않는다.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class ActuatorMetricsTest {

    @Autowired
    private MockMvc mockMvc;

    @Test
    @DisplayName("캐시 적중과 빗나감을 따로 센 숫자를 지표에서 볼 수 있다")
    void cacheHitsAndMissesAreCounted() throws Exception {
        // when // then
        mockMvc.perform(get("/actuator/metrics/cache.gets").param("tag", "result:hit"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.name").value("cache.gets"));
        mockMvc.perform(get("/actuator/metrics/cache.gets").param("tag", "result:miss"))
                .andExpect(status().isOk());
    }

    @Test
    @DisplayName("DB 커넥션을 기다리는 요청 수를 지표에서 볼 수 있다")
    void waitingDbConnectionsAreShown() throws Exception {
        // when // then
        mockMvc.perform(get("/actuator/metrics/hikaricp.connections.pending"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.measurements[0].value").isNumber());
    }
}
