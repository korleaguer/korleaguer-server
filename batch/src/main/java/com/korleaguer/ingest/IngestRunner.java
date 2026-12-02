package com.korleaguer.ingest;

import com.korleaguer.client.MlbBlockedException;
import com.korleaguer.client.MlbClient;
import com.korleaguer.config.ResponseCaches;
import com.korleaguer.domain.IngestKind;
import com.korleaguer.domain.IngestLog;
import com.korleaguer.domain.IngestLogRepository;
import com.korleaguer.domain.IngestStatus;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * 수집 한 번의 실행 틀. 무엇을 받을지(단계)는 IngestService가 정하고, 여기서는 단계를 차례로 돌리며 앞뒤를 감싼다.
 * - 한 번에 하나만 돈다(IngestLock). 이미 도는 중이면 IngestAlreadyRunningException을 던진다.
 * - 실행마다 ingest_log에 한 줄을 남긴다(requestsUsed = MLB 요청 수). 스케줄 실행(SCHEDULED)이 MLB를 한 번도 부르지 않았고
 *   하이라이트 제목도 옮기지 않았으면 줄을 남기지 않는다.
 * - MLB가 403/429로 거절하면 남은 단계는 건너뛰고 BLOCKED로 끝난다. 그 밖의 예외는 FAILED로 남긴다.
 * - 끝나면 단계들이 함께 쓴 선수 시즌별 기록(SharedYearByYear)을 버리고, 잠금을 풀고, 응답에 나오는 데이터를 실제로
 *   바꿨을 때만 홈·선수·내 선수 응답 캐시를 비운다(ResponseCaches. 같은 내용을 다시 받았으면 그대로 둔다).
 */
@Component
public class IngestRunner {

    private static final Logger log = LoggerFactory.getLogger(IngestRunner.class);

    private final MlbClient client;
    private final HighlightTitleIngest highlightTitleIngest;
    private final SharedYearByYear yearByYear;
    private final IngestLogRepository ingestLogs;
    private final ResponseCaches responseCaches;
    private final Clock clock;
    private final IngestLock ingestLock;

    IngestRunner(MlbClient client, HighlightTitleIngest highlightTitleIngest, SharedYearByYear yearByYear,
                 IngestLogRepository ingestLogs, ResponseCaches responseCaches, Clock clock, IngestLock ingestLock) {
        this.client = client;
        this.highlightTitleIngest = highlightTitleIngest;
        this.yearByYear = yearByYear;
        this.ingestLogs = ingestLogs;
        this.responseCaches = responseCaches;
        this.clock = clock;
        this.ingestLock = ingestLock;
    }

    /**
     * 수집 한 번. plan이 단계(Supplier: 남길 메시지)를 차례로 넣고, 여기서 하나씩 돌린다.
     * plan 자체(명단 선수 줄 만들기 등)도 잠금을 잡고 수집 기록을 연 뒤에 돈다.
     */
    public IngestLog run(IngestKind kind, Consumer<List<Supplier<String>>> plan) {
        ingestLock.acquire();
        try {
            IngestLog entry = ingestLogs.save(IngestLog.start(kind, clock.instant()));
            long requestsBefore = client.requestCount();
            long titlesBefore = highlightTitleIngest.translatedCount();
            List<String> messages = new ArrayList<>();
            IngestStatus status = IngestStatus.SUCCESS;
            try {
                List<Supplier<String>> steps = new ArrayList<>();
                plan.accept(steps);
                for (Supplier<String> step : steps) {
                    String message = step.get();
                    if (message != null && !message.isEmpty()) {
                        messages.add(message);
                    }
                }
            } catch (MlbBlockedException e) {
                log.warn("ingest {} stopped: MLB refused ({})", kind, e.getMessage());
                status = IngestStatus.BLOCKED;
                messages.add("MLB가 요청을 거절해(403/429) 중단: " + e.getMessage());
            } catch (RuntimeException e) {
                log.error("ingest {} failed", kind, e);
                status = IngestStatus.FAILED;
                messages.add(e.getClass().getSimpleName() + ": " + e.getMessage());
            }
            int requestsUsed = (int) (client.requestCount() - requestsBefore);
            String message = messages.isEmpty() ? "할 일 없음" : String.join(" · ", messages);
            entry.finish(status, message, requestsUsed, clock.instant());
            log.info("ingest {} {} ({} MLB requests): {}", kind, status, requestsUsed, message);
            boolean titlesTranslated = highlightTitleIngest.translatedCount() != titlesBefore;
            if (kind == IngestKind.SCHEDULED && status == IngestStatus.SUCCESS && requestsUsed == 0
                    && !titlesTranslated) {
                // 할 일이 없던 스케줄 실행은 남기지 않는다(12분마다 쌓이지 않게). 하이라이트 제목만 옮긴 실행은 남긴다(MLB 요청 0번).
                ingestLogs.delete(entry);
                return entry;
            }
            return ingestLogs.save(entry);
        } finally {
            try {
                // 잠금을 쥔 채 버린다. 먼저 풀면 다음 수집이 채운 기록까지 지울 수 있다.
                yearByYear.clear();
            } finally {
                // 버리기가 예외를 던져도 잠금은 푼다. 안 풀면 그 뒤 수집이 모두 막힌다.
                ingestLock.release();
                // 이번 수집이 응답에 나오는 데이터를 바꿨으면 캐시를 비운다. 잠금을 푼 뒤에 해서 다음 수집을 붙잡지 않는다.
                responseCaches.clearIfDataChanged("수집 " + kind);
            }
        }
    }
}
