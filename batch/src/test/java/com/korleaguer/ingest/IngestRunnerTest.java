package com.korleaguer.ingest;

import com.korleaguer.client.MlbBlockedException;
import com.korleaguer.client.SampleMlbClient;
import com.korleaguer.config.ResponseCaches;
import com.korleaguer.domain.IngestKind;
import com.korleaguer.domain.IngestLog;
import com.korleaguer.domain.IngestLogRepository;
import com.korleaguer.domain.IngestStatus;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 수집 한 번의 실행 틀(IngestRunner)을 스프링과 DB 없이 본다(이슈 #458). 단계는 테스트가 직접 넣는다.
 * 수집 기록 저장소와 하이라이트 제목 번역은 가짜로 두고, 기록이 실제로 남거나 지워지는지는 앱 전체를 띄우는 수집 테스트가 본다.
 */
class IngestRunnerTest {

    private final List<String> ran = new ArrayList<>();
    private final List<String> cacheReasons = new ArrayList<>();
    private final IngestLock lock = new IngestLock();
    private final SampleMlbClient client = new SampleMlbClient(SampleMlbClient.Data.empty());
    private boolean clearFails;
    private IngestRunner runner;

    @BeforeEach
    void setUp() {
        IngestLogRepository ingestLogs = mock(IngestLogRepository.class);
        when(ingestLogs.save(any())).thenAnswer(call -> call.getArgument(0));
        SharedYearByYear yearByYear = new SharedYearByYear(client) {
            @Override
            void clear() {
                ran.add("기록 버리기");
                if (clearFails) {
                    throw new IllegalStateException("버리기 실패");
                }
            }
        };
        ResponseCaches responseCaches = new ResponseCaches(null, null) {
            @Override
            public boolean clearIfDataChanged(String reason) {
                cacheReasons.add(reason);
                return false;
            }
        };
        runner = new IngestRunner(client, mock(HighlightTitleIngest.class), yearByYear, ingestLogs, responseCaches,
                Clock.fixed(Instant.parse("2026-11-01T00:00:00Z"), ZoneOffset.UTC), lock);
    }

    @Test
    @DisplayName("단계를 넣은 순서대로 돌리고, 빈 메시지는 빼고 나머지를 가운뎃점으로 이어 성공으로 남긴다")
    void runsStepsInOrder() {
        // when
        IngestLog log = runner.run(IngestKind.GAMES, steps -> {
            steps.add(step("첫째"));
            steps.add(step(""));
            steps.add(step("셋째"));
        });

        // then
        assertThat(ran).containsExactly("첫째", "", "셋째", "기록 버리기");
        assertThat(log.getStatus()).isEqualTo(IngestStatus.SUCCESS);
        assertThat(log.getMessage()).isEqualTo("첫째 · 셋째");
        assertThat(cacheReasons).containsExactly("수집 GAMES");
    }

    @Test
    @DisplayName("MLB가 요청을 거절하면 남은 단계는 건너뛰고 거절로 남긴다")
    void mlbRefusalSkipsTheRest() {
        // when
        IngestLog log = runner.run(IngestKind.GAMES, steps -> {
            steps.add(step("첫째"));
            steps.add(() -> {
                throw new MlbBlockedException("403", null);
            });
            steps.add(step("셋째"));
        });

        // then
        assertThat(ran).containsExactly("첫째", "기록 버리기");
        assertThat(log.getStatus()).isEqualTo(IngestStatus.BLOCKED);
        assertThat(log.getMessage()).isEqualTo("첫째 · MLB가 요청을 거절해(403/429) 중단: 403");
    }

    @Test
    @DisplayName("단계가 다른 예외를 던지면 남은 단계는 건너뛰고 실패로 남긴 뒤 잠금을 풀고 캐시 비우기를 부른다")
    void otherFailureSkipsTheRestAndCleansUp() throws Exception {
        // when
        IngestLog log = runner.run(IngestKind.SCHEDULED, steps -> {
            steps.add(() -> {
                throw new IllegalStateException("단계 실패");
            });
            steps.add(step("둘째"));
        });

        // then
        assertThat(ran).containsExactly("기록 버리기");
        assertThat(log.getStatus()).isEqualTo(IngestStatus.FAILED);
        assertThat(log.getMessage()).isEqualTo("IllegalStateException: 단계 실패");
        assertThat(cacheReasons).containsExactly("수집 SCHEDULED");
        assertThat(lockIsFreeForAnotherThread()).isTrue();
    }

    @Test
    @DisplayName("끝날 때 선수 시즌별 기록 버리기가 실패해도 잠금을 풀고 캐시 비우기를 부른다")
    void cleanupFailureStillReleasesLock() throws Exception {
        // given
        clearFails = true;

        // when // then
        assertThatThrownBy(() -> runner.run(IngestKind.GAMES, steps -> steps.add(step("첫째"))))
                .hasMessage("버리기 실패");
        assertThat(cacheReasons).containsExactly("수집 GAMES");
        assertThat(lockIsFreeForAnotherThread()).isTrue();
    }

    @Test
    @DisplayName("다른 수집이 잠금을 잡고 있으면 단계를 하나도 돌리지 않고 정리도 하지 않는다")
    void heldLockRunsNothing() throws Exception {
        // given
        CompletableFuture.runAsync(lock::acquire).get(5, TimeUnit.SECONDS);
        Consumer<List<Supplier<String>>> plan = steps -> steps.add(step("첫째"));

        // when // then
        assertThatThrownBy(() -> runner.run(IngestKind.GAMES, plan)).isInstanceOf(IngestAlreadyRunningException.class);
        assertThat(ran).isEmpty();
        assertThat(cacheReasons).isEmpty();
    }

    private Supplier<String> step(String message) {
        return () -> {
            ran.add(message);
            return message;
        };
    }

    /** 잠금은 같은 스레드가 다시 잡으면 막히지 않으므로 다른 스레드에서 잡아 본다 */
    private boolean lockIsFreeForAnotherThread() throws Exception {
        return CompletableFuture.supplyAsync(() -> {
            try {
                lock.acquire();
                lock.release();
                return true;
            } catch (IngestAlreadyRunningException e) {
                return false;
            }
        }).get(5, TimeUnit.SECONDS);
    }
}
