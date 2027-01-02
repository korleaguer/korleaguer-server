package com.korleaguer.news;

import com.anthropic.models.messages.OutputConfig;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.event.Level;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;

/**
 * Claude에 한 번 묻고 답의 글을 받는다. 기사 요약(ClaudeSummarizer)·행선지 구단 고르기(ClaudeDestinationTagger)·
 * 하이라이트 제목 번역(ClaudeHighlightTitleTranslator)이 같은 방침을 쓴다. 실제로 보내는 일은 ClaudeBackend가 한다.
 * <ul>
 *   <li>생각(thinking)은 끄고(Claude Code CLI로 물을 때는 끌 수 없는 모델이 있다, ClaudeCli), 지시문·답 길이·노력 정도는
 *       기능마다 정한다.</li>
 *   <li>자격 증명(API 키나 로그인 토큰)이 거절되면(401·403) RETRY_AFTER 동안 그 기능을 쉰다(enabled가 false).
 *       구독이 잠깐 끊겼다 살아나면 같은 토큰이 다시 되므로, 쉰 뒤에는 서버를 다시 띄우지 않아도 다시 물어본다(이슈 #625).</li>
 *   <li>자격 증명 거절을 포함한 모든 오류(결제·모델 설정, 사용량 제한 429, 서버 문제 5xx·529, 연결 실패, 요청 거절 400)는
 *       Summarizer.Failure로 넘긴다. 부르는 쪽은 그 기사·제목의 시도로 세지 않고 다음 차례에 다시 한다.</li>
 * </ul>
 * 모델이 답을 거절했는지, 길이 제한에 잘렸는지는 Reply에 담아 돌려주고, 어떻게 다룰지는 기능마다 정한다.
 */
final class ClaudeMessages {

    private static final Logger log = LoggerFactory.getLogger(ClaudeMessages.class);

    /**
     * 자격 증명이 거절된 뒤 쉬는 시간. 기사 수집은 정각과 30분에 돈다. 딱 한 시간이면 거절된 시각이 수집 시작보다 조금 늦어
     * 다음 정각 수집을 놓치므로, 조금 짧게 잡아 한 시간에 한 번 다시 묻는다
     */
    static final Duration RETRY_AFTER = Duration.ofMinutes(55);

    private final ClaudeBackend backend;
    private final String model;
    /** 로그의 앞머리와 기능 이름 */
    private final String logArea;
    private final String feature;
    private final Clock clock;
    /** 자격 증명이 거절된 뒤 다시 물어볼 시각. 거절된 적이 없거나 그 뒤로 답을 받았으면 null */
    private volatile Instant retryAt;

    /**
     * @param logArea   로그 앞머리(예: "news", "highlight titles")
     * @param feature 로그에 적을 기능 이름(예: "summaries")
     */
    ClaudeMessages(ClaudeBackend backend, String model, String logArea, String feature, Clock clock) {
        this.backend = backend;
        this.model = model;
        this.logArea = logArea;
        this.feature = feature;
        this.clock = clock;
    }

    /** 모델이 준 글(text 블록을 줄바꿈으로 이음)과, 답을 거절했는지·길이 제한에 잘렸는지 */
    record Reply(String text, boolean refused, boolean truncated) {
    }

    /** 자격 증명이 거절돼 쉬는 중이면 false */
    boolean enabled() {
        Instant until = retryAt;
        return until == null || !clock.instant().isBefore(until);
    }

    /**
     * @throws Summarizer.Failure Claude가 답하지 못했다(자격 증명 거절이면 RETRY_AFTER 동안 enabled가 false)
     */
    Reply ask(String system, long maxTokens, OutputConfig.Effort effort, String userMessage) {
        try {
            Reply reply = backend.ask(model, system, maxTokens, effort, userMessage);
            if (retryAt != null) {
                retryAt = null;
                log.info("{}: credentials are accepted again; {} resumed", logArea, feature);
            }
            return reply;
        } catch (ClaudeBackend.Rejected e) {
            boolean again = retryAt != null;
            Instant next = clock.instant().plus(RETRY_AFTER);
            retryAt = next;
            // 오류 로그는 알람으로 간다(deploy/korleaguer-alert). 거절이 이어지는 동안 시간마다 울리지 않게 처음만 오류로 남긴다
            log.atLevel(again ? Level.WARN : Level.ERROR)
                    .log("{}: {}; {} paused, not trying until {}", logArea, e.logged(), feature, next);
            throw new Summarizer.Failure(e.getMessage(), e.getCause());
        } catch (ClaudeBackend.Unavailable e) {
            throw new Summarizer.Failure(e.getMessage(), e.getCause());
        }
    }
}
