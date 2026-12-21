package com.korleaguer.ingest;

import com.korleaguer.domain.IngestLogRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.json.JsonCompareMode;
import org.springframework.test.web.servlet.MockMvc;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 수집 진입점(IngestService)이 수집 잠금(IngestLock)을 실제로 쓰는지 본다(이슈 #396).
 * 잠금 자체의 동작은 batch 모듈의 IngestLockTest가 보고, 여기서는 진짜 빈끼리 이어진 모습만 본다.
 * 잠금을 잡은 동안에는 수집이 돌지 않으므로 공용 DB에 아무것도 쓰지 않는다.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class AdminIngestLockTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private IngestLock ingestLock;

    @Autowired
    private IngestLogRepository ingestLogs;

    @Test
    @DisplayName("다른 수집이 잠금을 잡고 있을 때 관리 주소로 수집을 부르면 409를 주고 수집을 돌리지 않는다")
    void adminIngestIsConflictWhileLockIsHeld() throws Exception {
        // given
        CountDownLatch held = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        // 잠금을 잡은 채 멈춰 서 있는 다른 수집
        Thread other = new Thread(() -> {
            ingestLock.acquire();
            try {
                held.countDown();
                release.await(5, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } finally {
                ingestLock.release();
            }
        });
        other.start();
        assertThat(held.await(5, TimeUnit.SECONDS)).isTrue();
        long logsBefore = ingestLogs.count();

        try {
            // when // then
            mockMvc.perform(post("/admin/ingest/games").param("date", "2026-09-26")
                            .header("X-Admin-Token", "test-admin-token"))
                    .andExpect(status().isConflict())
                    .andExpect(content().json("{\"error\":\"ingest already running\"}", JsonCompareMode.STRICT));
            assertThat(ingestLogs.count()).isEqualTo(logsBefore);
        } finally {
            release.countDown();
            other.join(5_000);
        }
    }
}
