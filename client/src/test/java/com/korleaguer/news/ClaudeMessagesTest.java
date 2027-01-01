package com.korleaguer.news;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.anthropic.models.messages.OutputConfig;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** 자격 증명이 거절된 뒤 쉬었다가 다시 묻는 규칙(이슈 #625). Claude는 부르지 않고 가짜가 답한다 */
class ClaudeMessagesTest {

    /** 정각 수집이 시작하고 조금 뒤 */
    private static final Instant REJECTED_AT = Instant.parse("2026-12-28T16:00:13Z");

    private final Logger logger = (Logger) LoggerFactory.getLogger(ClaudeMessages.class);
    private final ListAppender<ILoggingEvent> logs = new ListAppender<>();
    private final MovingClock clock = new MovingClock();
    private final FakeBackend backend = new FakeBackend();
    private final ClaudeMessages claude = new ClaudeMessages(backend, "claude-haiku-5-5", "news", "summaries", clock);

    @BeforeEach
    void watchLogs() {
        logs.start();
        logger.addAppender(logs);
    }

    @AfterEach
    void stopWatchingLogs() {
        logger.detachAppender(logs);
    }

    @Test
    @DisplayName("거절되면 다음 30분 수집은 쉬고, 한 시간 뒤 정각 수집에는 다시 켜져 있다")
    void aRejectionSkipsTheNextRunAndIsRetriedOnTheHour() {
        // given
        backend.failure = rejected();
        assertThatThrownBy(this::ask).isInstanceOf(Summarizer.Failure.class);

        // when // then
        assertThat(claude.enabled()).isFalse();
        clock.now = Instant.parse("2026-12-28T16:30:00Z");
        assertThat(claude.enabled()).isFalse();
        clock.now = Instant.parse("2026-12-28T17:00:00Z");
        assertThat(claude.enabled()).isTrue();
    }

    @Test
    @DisplayName("거절된 뒤 55분이 되기 직전까지 쉬고, 55분이 되면 다시 켜진다")
    void theRestEndsExactlyFiftyFiveMinutesAfterTheRejection() {
        // given
        backend.failure = rejected();
        assertThatThrownBy(this::ask).isInstanceOf(Summarizer.Failure.class);

        // when // then
        clock.now = Instant.parse("2026-12-28T16:55:12.999Z");
        assertThat(claude.enabled()).isFalse();
        clock.now = Instant.parse("2026-12-28T16:55:13Z");
        assertThat(claude.enabled()).isTrue();
    }

    @Test
    @DisplayName("다시 물었는데 또 거절되면 그때부터 다시 쉬고, 오류 로그(알람)는 처음 한 번만 남긴다")
    void aRepeatedRejectionRestsAgainWithoutAnotherErrorLog() {
        // given
        backend.failure = rejected();
        assertThatThrownBy(this::ask).isInstanceOf(Summarizer.Failure.class);

        // when
        clock.now = REJECTED_AT.plus(Duration.ofHours(1));
        assertThatThrownBy(this::ask).isInstanceOf(Summarizer.Failure.class);

        // then
        assertThat(claude.enabled()).isFalse();
        assertThat(logs.list).extracting(ILoggingEvent::getLevel).containsExactly(Level.ERROR, Level.WARN);
    }

    @Test
    @DisplayName("다시 물어 답을 받으면 켜진 채로 돌아오고, 나중에 또 거절되면 새 일로 보고 오류 로그를 남긴다")
    void anAnswerAfterARejectionTurnsTheFeatureBackOn() {
        // given
        backend.failure = rejected();
        assertThatThrownBy(this::ask).isInstanceOf(Summarizer.Failure.class);
        clock.now = REJECTED_AT.plus(Duration.ofHours(1));

        // when
        backend.failure = null;
        ClaudeMessages.Reply reply = ask();

        // then
        assertThat(reply.text()).isEqualTo("답");
        assertThat(claude.enabled()).isTrue();
        backend.failure = rejected();
        assertThatThrownBy(this::ask).isInstanceOf(Summarizer.Failure.class);
        assertThat(logs.list).extracting(ILoggingEvent::getLevel).containsExactly(Level.ERROR, Level.INFO, Level.ERROR);
    }

    @Test
    @DisplayName("다시 물었을 때 사용량 제한처럼 다른 이유로 실패하면 쉬지 않고 다음 차례에 또 묻는다")
    void anotherFailureAfterTheRestKeepsTheFeatureOn() {
        // given
        backend.failure = rejected();
        assertThatThrownBy(this::ask).isInstanceOf(Summarizer.Failure.class);
        clock.now = REJECTED_AT.plus(Duration.ofHours(1));

        // when
        backend.failure = new ClaudeBackend.Unavailable("rate limited", null);

        // then
        assertThatThrownBy(this::ask).isInstanceOf(Summarizer.Failure.class).hasMessage("rate limited");
        assertThat(claude.enabled()).isTrue();
    }

    private ClaudeMessages.Reply ask() {
        return claude.ask("지시문", 100, OutputConfig.Effort.LOW, "질문");
    }

    private static ClaudeBackend.Rejected rejected() {
        return new ClaudeBackend.Rejected("Claude Code rejected CLAUDE_CODE_OAUTH_TOKEN (403)", "oauth_org_not_allowed", null);
    }

    /** failure가 있으면 던지고, 없으면 답한다 */
    private static final class FakeBackend implements ClaudeBackend {

        private RuntimeException failure;

        @Override
        public ClaudeMessages.Reply ask(String model, String system, long maxTokens, OutputConfig.Effort effort,
                                        String userMessage) {
            if (failure != null) {
                throw failure;
            }
            return new ClaudeMessages.Reply("답", false, false);
        }
    }

    private static final class MovingClock extends Clock {

        private Instant now = REJECTED_AT;

        @Override
        public Instant instant() {
            return now;
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }
    }
}
