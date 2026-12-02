package com.korleaguer.ingest;

import com.korleaguer.domain.IngestLog;
import com.korleaguer.domain.IngestStatus;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

import java.time.LocalDate;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.doCallRealMethod;
import static org.mockito.Mockito.doThrow;

/**
 * 수집이 끝날 때 정리 하나가 예외를 던져도 수집 잠금은 풀린다(이슈 #454).
 * 잠금(ReentrantLock)은 같은 스레드가 다시 잡으면 막히지 않으므로, 망가지는 수집은 다른 스레드에서 돌린다.
 * 수집을 실제로 두 번 돌려 경기 줄을 다시 쓰므로 공용 DB가 아니라 전용 H2를 쓴다.
 */
@SpringBootTest(properties =
        "spring.datasource.url=jdbc:h2:mem:ingest-cleanup-failure-test;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1")
@ActiveProfiles("test")
class IngestCleanupFailureTest {

    private static final LocalDate US_DATE = LocalDate.of(2026, 9, 26);

    @Autowired
    private IngestService ingestService;

    @MockitoSpyBean
    private SharedYearByYear yearByYear;

    @Test
    @DisplayName("수집이 끝날 때 선수 시즌별 기록 버리기가 실패해도 잠금이 풀려 다음 수집이 막히지 않는다")
    void nextIngestRunsAfterCleanupFails() throws Exception {
        // given
        doThrow(new IllegalStateException("버리기 실패")).when(yearByYear).clear();
        CompletableFuture<IngestLog> broken = CompletableFuture.supplyAsync(() -> ingestService.ingestGames(US_DATE));
        assertThatThrownBy(() -> broken.get(30, TimeUnit.SECONDS))
                .isInstanceOf(ExecutionException.class)
                .hasRootCauseMessage("버리기 실패");
        doCallRealMethod().when(yearByYear).clear();

        // when
        IngestLog next = ingestService.ingestGames(US_DATE);

        // then
        assertThat(next.getStatus()).isEqualTo(IngestStatus.SUCCESS);
    }
}
