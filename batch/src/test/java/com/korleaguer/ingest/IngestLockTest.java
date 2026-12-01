package com.korleaguer.ingest;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** 수집은 한 번에 하나만 돈다. */
class IngestLockTest {

    @Test
    @DisplayName("수집이 도는 중에는 새 수집을 기다리게 하지 않고 바로 막고, 끝나면 다시 돌게 한다")
    void secondIngestIsRejectedWhileFirstIsRunning() throws Exception {
        // given
        IngestLock ingestLock = new IngestLock();
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        // 잠금을 잡은 채 멈춰 서 있는 앞의 수집
        Thread first = new Thread(() -> {
            ingestLock.acquire();
            try {
                entered.countDown();
                release.await(5, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } finally {
                ingestLock.release();
            }
        });
        first.start();
        assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();

        // when // then
        assertThatThrownBy(ingestLock::acquire)
                .isInstanceOf(IngestAlreadyRunningException.class)
                .hasMessage("ingest already running");

        // given
        release.countDown();
        first.join(5_000);

        // when // then
        // 앞의 수집이 끝나면 다시 돌 수 있다.
        assertThatCode(ingestLock::acquire).doesNotThrowAnyException();
        ingestLock.release();
    }
}
