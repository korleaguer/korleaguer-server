package com.korleaguer.news;

import com.anthropic.models.messages.OutputConfig;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Duration;
import java.time.LocalDate;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Claude Code CLI로 묻는 길(ClaudeCli): CLI를 어떤 옵션·환경 변수로 돌리는지와 CLI의 출력을 어떻게 읽는지.
 * CLI는 돌리지 않는다. 가짜 실행기가 저장해 둔 실제 출력을 돌려준다
 * (claude-cli/*.jsonl: CLI 2.1.352·2.1.355의 stream-json 출력에서 읽는 필드만 남겼다. 생각 블록의 서명은 지웠다.
 * asked-for-text, stopped-then-answered, disconnected, refused, rate-limited, login-not-allowed는 가짜 API가 그런 응답을 주게 해
 * 받은 CLI의 출력이다).
 */
class ClaudeCliTest {

    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-28T16:00:13Z"), ZoneOffset.UTC);

    private static final String MODEL = "claude-haiku-5-5";
    private static final String SYSTEM = "기사를 한국어로 요약한다.";
    private static final String ARTICLE = "선수: 노시환\n기사: 노시환이 포스팅됐다.";

    @TempDir
    Path home;

    @Test
    @DisplayName("CLI의 도구·MCP·설정 파일·명령을 모두 끄고, 기사 글은 표준 입력으로만 준다")
    void theCliRunsWithEveryToolOffAndGetsTheArticleOnStdinOnly() {
        // given
        Recorded recorded = new Recorded(saved("answer"));

        // when
        cli(recorded).ask(MODEL, SYSTEM, 1500, OutputConfig.Effort.LOW, ARTICLE);

        // then
        assertThat(recorded.command).startsWith("/usr/bin/claude", "-p");
        assertThat(recorded.command).containsSubsequence("--tools", "");
        assertThat(recorded.command).containsSubsequence("--disallowedTools", "mcp__*");
        assertThat(recorded.command).containsSubsequence("--setting-sources", "");
        assertThat(recorded.command).contains("--strict-mcp-config", "--disable-slash-commands", "--no-session-persistence");
        assertThat(recorded.command).containsSubsequence("--model", MODEL);
        assertThat(recorded.command).containsSubsequence("--effort", "low");
        // --bare는 로그인 토큰을 읽지 않고, 권한 확인을 건너뛰는 옵션은 도구가 켜졌을 때 막을 것이 없어진다
        assertThat(recorded.command).doesNotContain("--bare", "--dangerously-skip-permissions", "--allowedTools");
        assertThat(recorded.command).noneMatch(argument -> argument.contains("노시환"));
        assertThat(recorded.stdin).isEqualTo(ARTICLE);
        assertThat(recorded.systemPrompt).isEqualTo(SYSTEM);
        assertThat(recorded.directory).isEqualTo(home);
    }

    @Test
    @DisplayName("CLI 프로세스에는 로그인 토큰과 정해 둔 설정만 환경 변수로 준다")
    void theCliGetsOnlyTheLoginTokenAndFixedSettingsAsEnvironment() {
        // given
        Recorded recorded = new Recorded(saved("answer"));

        // when
        cli(recorded).ask(MODEL, SYSTEM, 1500, OutputConfig.Effort.LOW, ARTICLE);

        // then
        assertThat(recorded.environment).containsOnlyKeys("HOME", "CLAUDE_CONFIG_DIR", "PATH", "CLAUDE_CODE_OAUTH_TOKEN",
                "MAX_THINKING_TOKENS", "CLAUDE_CODE_MAX_OUTPUT_TOKENS", "CLAUDE_CODE_MAX_RETRIES", "API_TIMEOUT_MS",
                "DISABLE_AUTOUPDATER", "CLAUDE_CODE_DISABLE_NONESSENTIAL_TRAFFIC", "CLAUDE_CODE_DISABLE_AUTO_MEMORY",
                "CLAUDE_CODE_DISABLE_CLAUDE_MDS", "CLAUDE_CODE_DISABLE_ATTACHMENTS");
        assertThat(recorded.environment)
                .containsEntry("CLAUDE_CODE_OAUTH_TOKEN", "test-token")
                .containsEntry("HOME", home.toString())
                .containsEntry("MAX_THINKING_TOKENS", "0")
                // 답 길이 상한 1500 + 생각용 여유 8000
                .containsEntry("CLAUDE_CODE_MAX_OUTPUT_TOKENS", "9500")
                .containsEntry("CLAUDE_CODE_MAX_RETRIES", "1")
                .containsEntry("API_TIMEOUT_MS", "60000")
                // 없으면 기사 본문의 '@경로'를 CLI가 그 파일의 내용으로 펼쳐 모델에 보낸다
                .containsEntry("CLAUDE_CODE_DISABLE_ATTACHMENTS", "1");
        // 요청 한 번은 60초, 프로세스는 그 세 배까지 기다린다
        assertThat(recorded.timeout).isEqualTo(Duration.ofSeconds(180));
    }

    @Test
    @DisplayName("정상 답은 글을 그대로 돌려준다")
    void anOrdinaryAnswerComesBackAsItIs() {
        // when
        ClaudeMessages.Reply reply = ClaudeCli.read(new CommandRunner.Finished(0, saved("answer")));

        // then
        assertThat(reply).isEqualTo(new ClaudeMessages.Reply("1\n2\n3\n4\n5\n6\n7\n8\n9\n10", false, false));
    }

    @Test
    @DisplayName("모델이 생각한 뒤 쓴 답은 생각을 빼고 글만 돌려준다")
    void anAnswerWrittenAfterThinkingComesBackWithoutTheThinking() {
        // when
        ClaudeMessages.Reply reply = ClaudeCli.read(new CommandRunner.Finished(0, saved("thought-first")));

        // then
        assertThat(reply.truncated()).isFalse();
        assertThat(reply.refused()).isFalse();
        assertThat(reply.text()).startsWith("제목: 김주원 10년 310억 계약").hasLineCount(3);
    }

    @Test
    @DisplayName("생각한 뒤 쓰다가 길이 제한을 넘긴 답은 첫 조각의 글만 돌려주고 잘렸다고 알린다")
    void anAnswerCutOffAfterThinkingIsTheTextOfTheFirstPieceOnly() {
        // given
        // 받아 둔 출력이 없어 thought-first.jsonl과 continued.jsonl의 줄 모양을 이어 만들었다
        String stdout = String.join("\n",
                "{\"type\":\"assistant\",\"message\":{\"content\":[{\"type\":\"thinking\",\"thinking\":\"\"}]}}",
                "{\"type\":\"assistant\",\"message\":{\"content\":[{\"type\":\"text\",\"text\":\"제목: 노시환 포스팅\\n노시환이\"}]}}",
                "{\"type\":\"user\",\"message\":{\"role\":\"user\",\"content\":[{\"type\":\"text\",\"text\":\"Output token limit hit.\"}]}}",
                "{\"type\":\"assistant\",\"message\":{\"content\":[{\"type\":\"text\",\"text\":\" 포스팅됐다.\"}]}}",
                "{\"type\":\"result\",\"subtype\":\"success\",\"is_error\":false,\"stop_reason\":\"end_turn\",\"num_turns\":2,"
                        + "\"result\":\" 포스팅됐다.\"}");

        // when
        ClaudeMessages.Reply reply = ClaudeCli.read(new CommandRunner.Finished(0, stdout));

        // then
        assertThat(reply).isEqualTo(new ClaudeMessages.Reply("제목: 노시환 포스팅\n노시환이", false, true));
    }

    @Test
    @DisplayName("생각만 하다 길이 제한을 넘긴 답은 빈 글에 잘렸다고 알린다")
    void anAnswerThatOnlyThoughtUntilTheLimitIsEmptyAndMarkedCutOff() {
        // when
        ClaudeMessages.Reply reply = ClaudeCli.read(new CommandRunner.Finished(1, saved("cut-off-thinking")));

        // then
        assertThat(reply).isEqualTo(new ClaudeMessages.Reply("", false, true));
    }

    @Test
    @DisplayName("생각만 하다 끝난 답으로는 요약을 만들지 않고, 실패로 넘기지도 않는다")
    void anAnswerThatOnlyThoughtMakesNoSummaryAndIsNotAFailure() {
        // given
        ClaudeSummarizer summarizer = new ClaudeSummarizer(cli(new Recorded(saved("cut-off-thinking"))), MODEL, CLOCK);

        // when
        // 실패(Summarizer.Failure)로 넘기면 수집이 그 차례를 멈추고 같은 기사를 다음 차례에 또 묻는다
        Optional<Summarizer.Summary> summary = summarizer.summarize("송성문", "김주원 10년 310억 계약",
                LocalDate.of(2026, 12, 23), "NC 다이노스가 김주원과 계약했다.");

        // then
        assertThat(summary).isEmpty();
        assertThat(summarizer.enabled()).isTrue();
    }

    @Test
    @DisplayName("답이 길이 제한을 넘어 CLI가 이어 쓰게 한 답은 첫 조각만 쓰고 잘렸다고 알린다")
    void anAnswerTheCliContinuedPastTheLimitIsTheFirstPieceMarkedCutOff() {
        // given
        // CLI는 오류 없이 끝내고 결과의 글에 마지막 조각(31~45)만 담는다
        String stdout = saved("continued");

        // when
        ClaudeMessages.Reply reply = ClaudeCli.read(new CommandRunner.Finished(0, stdout));

        // then
        assertThat(reply.truncated()).isTrue();
        assertThat(reply.refused()).isFalse();
        assertThat(reply.text()).startsWith("1\n2\n3\n").endsWith("29\n30\n").doesNotContain("31");
    }

    @Test
    @DisplayName("이어 쓰고도 길이 제한을 넘겨 오류로 끝난 답도 첫 조각만 쓰고 잘렸다고 알린다")
    void anAnswerThatStillRanOverTheLimitIsAlsoTheFirstPieceMarkedCutOff() {
        // when
        ClaudeMessages.Reply reply = ClaudeCli.read(new CommandRunner.Finished(1, saved("cut-off")));

        // then
        assertThat(reply.truncated()).isTrue();
        assertThat(reply.text()).startsWith("1\n2\n3\n").endsWith("19\n20\n").doesNotContain("API Error");
    }

    @Test
    @DisplayName("이어 쓰다가 제한 시간을 넘겨 죽인 답은 첫 조각만 쓰고 잘렸다고 알린다")
    void anAnswerKilledWhileBeingContinuedIsTheFirstPieceMarkedCutOff() {
        // given
        // continued.jsonl에서 이어 쓰라는 말까지만 남기고, 쓰다 끊긴 줄을 붙였다(결과 줄이 없다)
        String stdout = saved("continued").lines().limit(4).collect(Collectors.joining("\n"))
                + "\n{\"type\":\"assistant\",\"message\":{\"content\":[{\"type\":\"te";

        // when
        // 실패(Unavailable)로 넘기면 그 기사의 시도로 세지 않아 같은 기사를 수집 때마다 다시 묻는다
        ClaudeMessages.Reply reply = ClaudeCli.read(new CommandRunner.Finished(-1, stdout, true));

        // then
        assertThat(reply.truncated()).isTrue();
        assertThat(reply.text()).startsWith("1\n2\n3\n").endsWith("29\n30\n");
    }

    @Test
    @DisplayName("이어 쓰기 전에 제한 시간을 넘겨 죽인 답은 쓰던 글이 있어도 다음에 다시 물을 실패로 알린다")
    void anAnswerKilledBeforeAnyContinuationIsAFailureEvenWithSomeText() {
        // given
        String stdout = saved("continued").lines().limit(3).collect(Collectors.joining("\n"));

        // when // then
        assertThatThrownBy(() -> ClaudeCli.read(new CommandRunner.Finished(-1, stdout, true)))
                .isInstanceOf(ClaudeBackend.Unavailable.class)
                .hasMessage("Claude Code: did not finish in time");
    }

    @Test
    @DisplayName("이어 쓰던 중 토큰이 거절되면 잘린 답이 아니라 자격 증명 거절로 알린다")
    void aTokenRejectedWhileContinuingIsARejectedCredentialNotACutOffAnswer() {
        // given
        // 받아 둔 출력이 없어 continued.jsonl의 앞 네 줄에 rejected-token.jsonl의 오류 줄과 결과 줄을 이었다
        String stdout = saved("continued").lines().limit(4).collect(Collectors.joining("\n")) + "\n"
                + saved("rejected-token").lines().filter(line -> line.contains("authentication_failed")
                        || line.contains("\"type\":\"result\"")).collect(Collectors.joining("\n"));

        // when // then
        assertThatThrownBy(() -> ClaudeCli.read(new CommandRunner.Finished(1, stdout)))
                .isInstanceOf(ClaudeBackend.Rejected.class);
    }

    @Test
    @DisplayName("오류 말이 든 답 메시지가 있으면 결과가 오류로 끝나지 않았어도 그 말을 답으로 쓰지 않는다")
    void anErrorMessageIsNeverUsedAsTheAnswerEvenWhenTheResultIsNotAnError() {
        // given
        // 받아 둔 출력이 없어 만들었다: 사용 한도에 걸린 말을 답 메시지로 내고 결과는 정상으로 끝난 경우
        String stdout = failure("rate_limit", 0, "You've hit your limit").replace("\"is_error\":true", "\"is_error\":false");

        // when // then
        assertThat(stdout).contains("\"is_error\":false");
        assertThatThrownBy(() -> ClaudeCli.read(new CommandRunner.Finished(0, stdout)))
                .isInstanceOf(ClaudeBackend.Unavailable.class)
                .hasMessage("Claude Code: rate_limit: You've hit your limit");
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {"rejected-token", "not-logged-in"})
    @DisplayName("틀린 토큰(401)과 로그인 없음은 자격 증명 거절로 알린다")
    void aBadTokenOrNoLoginIsARejectedCredential(String output) {
        // when // then
        assertThatThrownBy(() -> ClaudeCli.read(new CommandRunner.Finished(1, saved(output))))
                .isInstanceOfSatisfying(ClaudeBackend.Rejected.class, rejected -> {
                    assertThat(rejected.logged()).startsWith("Claude Code rejected CLAUDE_CODE_OAUTH_TOKEN (");
                    assertThat(rejected).hasMessageStartingWith("Claude Code: authentication_failed: ");
                });
    }

    @Test
    @DisplayName("권한이 없다는 답(403)도 자격 증명 거절로 알린다")
    void aForbiddenAnswerIsAlsoARejectedCredential() {
        // when // then
        assertThatThrownBy(() -> ClaudeCli.read(new CommandRunner.Finished(1, saved("login-not-allowed"))))
                .isInstanceOf(ClaudeBackend.Rejected.class);
    }

    @Test
    @DisplayName("사용량 제한(429) 같은 다른 오류는 다음에 다시 물을 수 있는 실패로 알린다")
    void otherErrorsAreFailuresThatCanBeAskedAgainLater() {
        // when // then
        assertThatThrownBy(() -> ClaudeCli.read(new CommandRunner.Finished(1, saved("rate-limited"))))
                .isInstanceOf(ClaudeBackend.Unavailable.class)
                .hasMessageStartingWith("Claude Code: rate_limit: API Error: Server is temporarily limiting requests");
    }

    @Test
    @DisplayName("CLI가 다시 물어도 모델이 답을 거절하면 오류가 아니라 거절로 알린다")
    void aRefusalIsReportedAsRefusedAndNotAsAnError() {
        // when
        // CLI는 거절을 오류 말이 든 답 메시지와 오류 결과로 낸다. 오류로 넘기면 같은 기사를 수집 때마다 다시 묻는다
        ClaudeMessages.Reply reply = ClaudeCli.read(new CommandRunner.Finished(1, saved("refused")));

        // then
        assertThat(reply.refused()).isTrue();
    }

    @Test
    @DisplayName("안전 분류기가 답을 끊으면 CLI가 다시 물어 받은 답이 있어도 거절로 알리고 어느 글도 쓰지 않는다")
    void anAnswerStoppedByTheClassifierIsRefusedEvenIfTheCliGotAnotherAnswer() {
        // when
        ClaudeMessages.Reply reply = ClaudeCli.read(new CommandRunner.Finished(0, saved("stopped-then-answered")));

        // then
        assertThat(reply).isEqualTo(new ClaudeMessages.Reply("", true, false));
    }

    @Test
    @DisplayName("생각만 하고 글이 없어 CLI가 다시 물었으면 다시 받은 답을 온전한 답으로 돌려준다")
    void anAnswerGivenAfterTheCliAskedForTextIsUsedWhole() {
        // when
        ClaudeMessages.Reply reply = ClaudeCli.read(new CommandRunner.Finished(0, saved("asked-for-text")));

        // then
        assertThat(reply).isEqualTo(new ClaudeMessages.Reply(
                "제목: 다시 쓴 답\n다시 쓴 첫 문장이다.\n다시 쓴 둘째 문장이다.", false, false));
    }

    @ParameterizedTest(name = "시간 초과 {0}")
    @ValueSource(booleans = {false, true})
    @DisplayName("답을 받다가 연결이 끊겨 CLI가 이어 쓰게 했으면 기사 탓이 아니라 다음에 다시 물을 실패로 알린다")
    void anAnswerContinuedAfterALostConnectionIsAFailureThatCanBeAskedAgainLater(boolean timedOut) {
        // given
        String all = saved("disconnected");
        String stdout = timedOut ? all.substring(0, all.indexOf("{\"type\":\"result\"")) : all;

        // when // then
        assertThatThrownBy(() -> ClaudeCli.read(new CommandRunner.Finished(timedOut ? -1 : 0, stdout, timedOut)))
                .isInstanceOf(ClaudeBackend.Unavailable.class);
    }

    @Test
    @DisplayName("길이 제한에 걸려 이어 쓰던 중에 연결이 끊겼으면 온전히 받은 첫 조각을 잘린 답으로 돌려준다")
    void aConnectionLostWhileContinuingKeepsTheFirstPiece() {
        // given
        // 이어 쓴 출력의 첫 이어 쓰기 뒤에 연결이 끊긴 말을 끼워 넣었다
        String lost = saved("disconnected").lines().filter(line -> line.contains("\"type\":\"user\"")).findFirst().orElseThrow();
        String all = saved("continued");
        int afterAsking = all.indexOf('\n', all.indexOf("\"type\":\"user\"")) + 1;

        // when
        ClaudeMessages.Reply reply = ClaudeCli.read(new CommandRunner.Finished(0,
                all.substring(0, afterAsking) + lost + "\n" + all.substring(afterAsking)));

        // then
        assertThat(reply).isEqualTo(ClaudeCli.read(new CommandRunner.Finished(0, all)));
        assertThat(reply.truncated()).isTrue();
    }

    @Test
    @DisplayName("CLI가 모르는 말로 다시 물었으면 어느 답이 온전한지 알 수 없어 답을 쓰지 않는다")
    void anAnswerAfterAnUnknownFollowUpIsNotUsed() {
        // given
        String stdout = saved("asked-for-text").replace("no visible output. Please continue", "something new");

        // when
        ClaudeMessages.Reply reply = ClaudeCli.read(new CommandRunner.Finished(0, stdout));

        // then
        assertThat(reply).isEqualTo(new ClaudeMessages.Reply("", true, false));
    }

    @ParameterizedTest(name = "{0}")
    @CsvSource({"asked-for-text, false, true", "stopped-then-answered, true, false"})
    @DisplayName("CLI가 다시 묻던 중 제한 시간을 넘기면 실패가 아니라 쓸 글이 없는 답으로 알린다")
    void anAnswerKilledWhileTheCliWasAskingAgainIsAnAnswerWithoutText(String output, boolean refused, boolean truncated) {
        // given
        // 다시 묻는 말까지만 나오고 끊겼다(결과 줄이 없다)
        String all = saved(output);
        String stdout = all.substring(0, all.indexOf('\n', all.indexOf("\"type\":\"user\"")));

        // when
        // 실패(Unavailable)로 넘기면 그 기사의 시도로 세지 않아 같은 기사를 수집 때마다 다시 묻는다
        ClaudeMessages.Reply reply = ClaudeCli.read(new CommandRunner.Finished(-1, stdout, true));

        // then
        assertThat(reply).isEqualTo(new ClaudeMessages.Reply("", refused, truncated));
    }

    @ParameterizedTest(name = "출력 [{0}]")
    @ValueSource(strings = {"", "Segmentation fault\n", "{\"type\":\"system\",\"subtype\":\"init\"}\n"})
    @DisplayName("결과 없이 끝난 출력은 실패로 알린다")
    void outputWithoutAResultIsAFailure(String stdout) {
        // when // then
        assertThatThrownBy(() -> ClaudeCli.read(new CommandRunner.Finished(139, stdout)))
                .isInstanceOf(ClaudeBackend.Unavailable.class)
                .hasMessageContaining("exit code 139");
    }

    @Test
    @DisplayName("CLI가 제한 시간을 넘기거나 뜨지 못하면 실패로 알린다")
    void aTimeoutOrACliThatCannotStartIsAFailure() {
        // given
        // 모델이 한 글자도 쓰기 전에 제한 시간이 지났다
        ClaudeCli slow = cli((command, environment, directory, stdin, timeout) ->
                new CommandRunner.Finished(-1, "{\"type\":\"system\",\"subtype\":\"init\"}\n", true));
        ClaudeCli missing = cli((command, environment, directory, stdin, timeout) -> {
            throw new IOException("Cannot run program \"claude\"");
        });

        // when // then
        assertThatThrownBy(() -> slow.ask(MODEL, SYSTEM, 1500, OutputConfig.Effort.LOW, ARTICLE))
                .isInstanceOf(ClaudeBackend.Unavailable.class)
                .hasMessage("Claude Code: did not finish in time");
        assertThatThrownBy(() -> missing.ask(MODEL, SYSTEM, 1500, OutputConfig.Effort.LOW, ARTICLE))
                .isInstanceOf(ClaudeBackend.Unavailable.class)
                .hasMessageContaining("could not run");
    }

    @Test
    @DisplayName("CLI의 답으로 기사 요약을 만든다")
    void anArticleSummaryIsMadeFromTheCliAnswer() {
        // given
        ClaudeSummarizer summarizer = new ClaudeSummarizer(
                cli(new Recorded(answer("제목: 노시환 포스팅\n노시환이 포스팅됐다."))), MODEL, CLOCK);

        // when
        Optional<Summarizer.Summary> summary = summarizer.summarize("노시환", "노시환 포스팅", LocalDate.of(2026, 11, 20),
                "노시환이 포스팅됐다.");

        // then
        assertThat(summary).contains(new Summarizer.Summary("노시환 포스팅", "노시환이 포스팅됐다."));
    }

    @Test
    @DisplayName("로그인 토큰이 거절되면 요약을 실패로 넘기고 잠시 쉰다")
    void aRejectedLoginTokenFailsTheSummaryAndTurnsItOff() {
        // given
        ClaudeSummarizer summarizer = new ClaudeSummarizer(cli(new Recorded(saved("rejected-token"))), MODEL, CLOCK);

        // when // then
        assertThatThrownBy(() -> summarizer.summarize("노시환", "노시환 포스팅", LocalDate.of(2026, 11, 20), "노시환이 포스팅됐다."))
                .isInstanceOf(Summarizer.Failure.class)
                .hasMessageContaining("401 Invalid bearer token");
        assertThat(summarizer.enabled()).isFalse();
    }

    @Test
    @DisplayName("사용량 제한에 걸리면 요약을 실패로 넘기되 끄지 않는다")
    void aUsageLimitFailsTheSummaryButKeepsItOn() {
        // given
        ClaudeSummarizer summarizer = new ClaudeSummarizer(
                cli(new Recorded(failure("rate_limit", 429, "API Error: 429 rate limited"))), MODEL, CLOCK);

        // when // then
        assertThatThrownBy(() -> summarizer.summarize("노시환", "노시환 포스팅", LocalDate.of(2026, 11, 20), "노시환이 포스팅됐다."))
                .isInstanceOf(Summarizer.Failure.class);
        assertThat(summarizer.enabled()).isTrue();
    }

    @Test
    @DisplayName("여러 기능이 동시에 물어도 CLI는 한 번에 하나만 돈다")
    void theCliRunsOneAtATimeEvenWhenFeaturesAskTogether() throws Exception {
        // given
        AtomicInteger running = new AtomicInteger();
        AtomicInteger most = new AtomicInteger();
        CommandRunner counting = (command, environment, directory, stdin, timeout) -> {
            most.accumulateAndGet(running.incrementAndGet(), Math::max);
            Thread.sleep(50);
            running.decrementAndGet();
            return new CommandRunner.Finished(0, saved("answer"));
        };
        // 기능마다 ClaudeCli를 따로 갖는다
        List<ClaudeCli> features = List.of(cli(counting), cli(counting), cli(counting));

        // when
        ExecutorService threads = Executors.newFixedThreadPool(features.size());
        try {
            List<Future<ClaudeMessages.Reply>> asked = new ArrayList<>();
            for (ClaudeCli feature : features) {
                asked.add(threads.submit(() -> feature.ask(MODEL, SYSTEM, 1500, OutputConfig.Effort.LOW, ARTICLE)));
            }
            for (Future<ClaudeMessages.Reply> reply : asked) {
                reply.get();
            }
        } finally {
            threads.shutdownNow();
        }

        // then
        assertThat(most.get()).isEqualTo(1);
    }

    @Test
    @DisplayName("PATH의 폴더들에서 실행할 수 있는 claude 파일을 찾는다")
    void theClaudeCommandIsFoundOnThePath() throws IOException {
        // given
        Path empty = Files.createDirectory(home.resolve("empty"));
        Path notExecutable = Files.createDirectory(home.resolve("not-executable"));
        Files.createFile(notExecutable.resolve("claude"), PosixFilePermissions.asFileAttribute(
                PosixFilePermissions.fromString("rw-r--r--")));
        Path folderNamedClaude = Files.createDirectory(home.resolve("folder"));
        Files.createDirectory(folderNamedClaude.resolve("claude"));
        Path installed = Files.createDirectory(home.resolve("installed"));
        Files.createFile(installed.resolve("claude"), PosixFilePermissions.asFileAttribute(
                PosixFilePermissions.fromString("rwxr-xr-x")));
        String separator = java.io.File.pathSeparator;

        // when // then
        assertThat(ClaudeCli.find(String.join(separator, empty.toString(), "", notExecutable.toString(),
                folderNamedClaude.toString(), installed.toString()))).contains(installed.resolve("claude"));
        assertThat(ClaudeCli.find(String.join(separator, empty.toString(), notExecutable.toString(),
                folderNamedClaude.toString()))).isEmpty();
        assertThat(ClaudeCli.find(null)).isEmpty();
    }

    private ClaudeCli cli(CommandRunner runner) {
        return new ClaudeCli(Path.of("/usr/bin/claude"), "test-token", Duration.ofSeconds(60), runner, home);
    }

    /** 부른 명령·환경 변수·표준 입력과, 그때 지시문 파일에 적혀 있던 글을 적어 두고 정해 둔 출력을 돌려준다 */
    private static final class Recorded implements CommandRunner {

        private final String stdout;
        private List<String> command;
        private Map<String, String> environment;
        private Path directory;
        private String stdin;
        private Duration timeout;
        private String systemPrompt;

        private Recorded(String stdout) {
            this.stdout = stdout;
        }

        @Override
        public Finished run(List<String> command, Map<String, String> environment, Path directory, String stdin,
                            Duration timeout) throws IOException {
            this.command = command;
            this.environment = environment;
            this.directory = directory;
            this.stdin = stdin;
            this.timeout = timeout;
            this.systemPrompt = Files.readString(Path.of(command.get(command.indexOf("--system-prompt-file") + 1)));
            return new Finished(0, stdout);
        }
    }

    /** 저장해 둔 실제 CLI 출력 */
    private static String saved(String name) {
        try (InputStream in = ClaudeCliTest.class.getResourceAsStream("/claude-cli/" + name + ".jsonl")) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** 저장해 둔 정상 출력(answer.jsonl)과 같은 모양으로, 글만 바꾼 답 */
    private static String answer(String text) {
        String quoted = JsonMapper.builder().build().writeValueAsString(text);
        return "{\"type\":\"system\",\"subtype\":\"init\",\"tools\":[],\"mcp_servers\":[]}\n"
                + "{\"type\":\"assistant\",\"message\":{\"role\":\"assistant\",\"content\":[{\"type\":\"text\",\"text\":"
                + quoted + "}],\"stop_reason\":null}}\n"
                + "{\"type\":\"result\",\"subtype\":\"success\",\"is_error\":false,\"api_error_status\":null,"
                + "\"stop_reason\":\"end_turn\",\"num_turns\":1,\"result\":" + quoted + "}\n";
    }

    /** 저장해 둔 틀린 토큰 출력(rejected-token.jsonl)과 같은 모양으로, 오류 종류·상태·말만 바꾼 실패 */
    private static String failure(String error, int status, String said) {
        return "{\"type\":\"assistant\",\"message\":{\"model\":\"<synthetic>\",\"role\":\"assistant\",\"content\":"
                + "[{\"type\":\"text\",\"text\":\"" + said + "\"}],\"stop_reason\":\"stop_sequence\"},\"error\":\"" + error
                + "\",\"api_error_status\":" + status + "}\n"
                + "{\"type\":\"result\",\"subtype\":\"success\",\"is_error\":true,\"api_error_status\":" + status
                + ",\"stop_reason\":\"stop_sequence\",\"num_turns\":1,\"result\":\"" + said + "\"}\n";
    }
}
