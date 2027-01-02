package com.korleaguer.news;

import com.anthropic.models.messages.OutputConfig;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import java.util.stream.StreamSupport;

/**
 * Claude Code 로그인 토큰(CLAUDE_CODE_OAUTH_TOKEN, {@code claude setup-token}으로 만든다)으로 Claude Code CLI를
 * 한 번 돌려 묻는다({@code claude -p}). API 키와 달리 API 크레딧이 아니라 구독의 사용 한도를 쓴다.
 * <ul>
 *   <li>CLI는 글만 쓴다. 도구·MCP·설정 파일·명령·CLAUDE.md를 모두 끈다. 기사 본문은 믿을 수 없는 글이라, 본문에 무엇이
 *       적혀 있어도 명령을 실행하거나 파일을 읽을 수단이 없어야 한다. {@code --bare}는 쓰지 않는다(로그인 토큰을 읽지 않는다).</li>
 *   <li>도구를 끄는 것만으로는 모자란다. 사용자 메시지에 {@code @경로}가 있으면 모델이 아니라 CLI가 그 파일(폴더면 목록)을
 *       읽어 요청에 붙인다. CLAUDE_CODE_DISABLE_ATTACHMENTS로 끈다(environment).</li>
 *   <li>CLI 프로세스에는 여기서 정한 환경 변수만 준다. 서버의 다른 비밀값(DB 비밀번호 등)은 넘어가지 않는다.</li>
 *   <li>한 번에 하나만 돌린다. 프로세스 하나가 메모리를 150~200MB 쓴다(컨테이너 상한은 deploy/compose.yaml).</li>
 *   <li>API로 물을 때와 달리 모델이 답하기 전에 생각할 수 있다(THINKING_ROOM). 그만큼 느리고 사용량이 더 든다.</li>
 *   <li>CLI가 답처럼 내놓는 오류 말(사용 한도, 로그인 실패)을 답으로 쓰지 않는다(read).</li>
 * </ul>
 * CLI의 옵션과 출력 모양은 이미지에 넣은 CLI 판(Dockerfile의 CLAUDE_CODE_VERSION)에서 확인한 것이다.
 */
final class ClaudeCli implements ClaudeBackend {

    /** 세 기능이 저마다 ClaudeCli를 갖고 다른 스레드에서 부르므로, 순서 세우기는 클래스에 하나만 둔다 */
    private static final Semaphore ONE_AT_A_TIME = new Semaphore(1, true);

    /**
     * 운영에서 쓰는 CLI의 홈·설정·작업 폴더. 처음 물을 때 만들어 서버가 떠 있는 동안 함께 쓴다
     * (ONE_AT_A_TIME을 잡고만 읽고 쓴다). 지시문 파일과 CLI가 만드는 설정 파일 몇 개가 들어간다.
     */
    private static Path sharedHome;

    private static final JsonMapper JSON = JsonMapper.builder().build();

    /** 로그인이 되지 않는 오류 종류(CLI가 답 메시지의 error에 적는다). 바로 다시 물어도 같아서 기능을 잠시 쉰다(ClaudeMessages) */
    private static final Set<String> LOGIN_ERRORS = Set.of("authentication_failed", "oauth_org_not_allowed");

    /**
     * 답 길이 상한에 더하는 생각(thinking)용 여유(토큰). Claude Code는 claude-haiku-5-5 같은 요즘 모델의 생각을 끌 수 없고
     * (code.claude.com/docs/en/model-config 'Where you can't turn thinking off'), 생각도 답 길이 상한에 들어간다.
     * 여유 없이 기능의 상한(요약 1500)만 주면 생각만 하다 상한을 넘겨 글이 한 자도 없는 답이 나온다
     * (2026-12-23 운영 기사 4건 시험: 기사마다 생각 1250~2100토큰, 그중 1건이 상한 1500에서 네 번 모두 글 없이 끝났다).
     */
    static final long THINKING_ROOM = 8000;

    /**
     * CLI는 답이 온전하지 않으면 user 메시지를 스스로 넣고 다시 묻는다. 왜 다시 묻는지는 그 말의 앞부분으로만 알 수 있다.
     * 이것은 길이 제한에 걸린 답을 이어 쓰라는 말
     */
    private static final String OVER_LIMIT = "Output token limit hit";

    /** 생각만 하고 글이 없는 답을 다시 쓰라는 말(OVER_LIMIT 참고). 앞부분이 두 가지라 가운데 말로 찾는다 */
    private static final String NO_TEXT = "no visible output. Please continue";

    /** 답을 받다가 연결이 끊겨 이어 쓰라는 말(OVER_LIMIT 참고) */
    private static final String DISCONNECTED = "Your response above was cut off mid-stream";

    /** 실패 이유에 옮겨 적는 CLI의 말은 여기까지만 */
    private static final int MAX_REASON = 200;

    private final Path command;
    private final String token;
    private final Duration requestTimeout;
    private final Duration processTimeout;
    private final CommandRunner runner;
    /** 테스트가 정해 준 폴더. 없으면(운영) sharedHome을 쓴다 */
    private final Path givenHome;

    /**
     * @param command        claude 실행 파일(find로 찾는다)
     * @param requestTimeout 요청 한 번이 응답을 시작하기까지 기다리는 시간. 프로세스는 그 세 배까지 기다린다
     *                       (CLI가 한 번 다시 시도하고, 띄우고 답을 다 받는 시간까지 더해서)
     */
    ClaudeCli(Path command, String token, Duration requestTimeout) {
        this(command, token, requestTimeout, new ProcessCommandRunner(), null);
    }

    /** @param home CLI의 홈·설정·작업 폴더. 이 서버만 쓰는 폴더여야 한다. null이면 처음 물을 때 임시 폴더를 만든다 */
    ClaudeCli(Path command, String token, Duration requestTimeout, CommandRunner runner, Path home) {
        this.command = command;
        this.token = token;
        this.requestTimeout = requestTimeout;
        this.processTimeout = requestTimeout.multipliedBy(3);
        this.runner = runner;
        this.givenHome = home;
    }

    /** PATH에 적힌 폴더에서 claude 실행 파일을 찾는다 */
    static Optional<Path> find(String pathVariable) {
        if (pathVariable == null) {
            return Optional.empty();
        }
        for (String directory : pathVariable.split(File.pathSeparator)) {
            if (directory.isBlank()) {
                continue;
            }
            try {
                Path candidate = Path.of(directory, "claude");
                if (Files.isRegularFile(candidate) && Files.isExecutable(candidate)) {
                    return Optional.of(candidate);
                }
            } catch (InvalidPathException e) {
                // PATH에 경로로 읽을 수 없는 항목이 있으면 건너뛴다
            }
        }
        return Optional.empty();
    }

    @Override
    public ClaudeMessages.Reply ask(String model, String system, long maxTokens, OutputConfig.Effort effort,
                                    String userMessage) {
        boolean myTurn;
        try {
            myTurn = ONE_AT_A_TIME.tryAcquire(processTimeout.toMillis(), TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new Unavailable("Claude Code: interrupted while waiting for another request", e);
        }
        if (!myTurn) {
            throw new Unavailable("Claude Code: still busy with another request", null);
        }
        try {
            return read(run(model, system, maxTokens, effort, userMessage));
        } finally {
            ONE_AT_A_TIME.release();
        }
    }

    private CommandRunner.Finished run(String model, String system, long maxTokens, OutputConfig.Effort effort,
                                       String userMessage) {
        try {
            Path home = home();
            // 지시문은 명령 인자가 아니라 파일로 넘긴다. 인자는 서버 로캘에 따라 한글이 깨질 수 있다
            Path prompt = home.resolve("system-prompt.txt");
            Files.writeString(prompt, system, StandardCharsets.UTF_8);
            return runner.run(command(model, effort, prompt), environment(home, maxTokens), home, userMessage,
                    processTimeout);
        } catch (IOException e) {
            throw new Unavailable("Claude Code: could not run (" + e.getMessage() + ")", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new Unavailable("Claude Code: interrupted", e);
        }
    }

    /** ask가 ONE_AT_A_TIME을 잡은 채로 부른다. 폴더가 지워졌으면 다시 만든다 */
    private Path home() throws IOException {
        if (givenHome != null) {
            return Files.createDirectories(givenHome);
        }
        if (sharedHome == null) {
            sharedHome = Files.createTempDirectory("korleaguer-claude");
        }
        return Files.createDirectories(sharedHome);
    }

    /** 사용자 메시지는 표준 입력으로 준다 */
    private List<String> command(String model, OutputConfig.Effort effort, Path prompt) {
        return List.of(command.toString(), "-p",
                "--model", model,
                "--system-prompt-file", prompt.toString(),
                "--effort", effort.asString(),
                // 내장 도구를 모두 끄고, MCP 서버·설정 파일·명령(스킬)도 읽지 않는다
                "--tools", "",
                "--disallowedTools", "mcp__*",
                "--strict-mcp-config",
                "--setting-sources", "",
                "--disable-slash-commands",
                "--no-session-persistence",
                // 한 줄에 JSON 하나씩. 답이 길이 제한에 걸렸는지는 이 모양에서만 알 수 있다(read)
                "--output-format", "stream-json", "--verbose");
    }

    /** CLI 프로세스가 받는 환경 변수 전부 */
    private Map<String, String> environment(Path home, long maxTokens) {
        Map<String, String> environment = new LinkedHashMap<>();
        environment.put("HOME", home.toString());
        environment.put("CLAUDE_CONFIG_DIR", home.resolve(".claude").toString());
        environment.put("PATH", "/usr/local/bin:/usr/bin:/bin");
        environment.put("CLAUDE_CODE_OAUTH_TOKEN", token);
        // API로 물을 때와 같게: 생각 끔(끌 수 있는 모델에서만 듣는다. THINKING_ROOM), 답 길이 상한, 한 번만 다시 시도
        environment.put("MAX_THINKING_TOKENS", "0");
        environment.put("CLAUDE_CODE_MAX_OUTPUT_TOKENS", Long.toString(maxTokens + THINKING_ROOM));
        environment.put("CLAUDE_CODE_MAX_RETRIES", "1");
        environment.put("API_TIMEOUT_MS", Long.toString(requestTimeout.toMillis()));
        // 스스로 판을 올리지 않고, 사용 통계 같은 부가 요청을 보내지 않고, 메모리 파일을 읽거나 쓰지 않는다
        environment.put("DISABLE_AUTOUPDATER", "1");
        environment.put("CLAUDE_CODE_DISABLE_NONESSENTIAL_TRAFFIC", "1");
        environment.put("CLAUDE_CODE_DISABLE_AUTO_MEMORY", "1");
        environment.put("CLAUDE_CODE_DISABLE_CLAUDE_MDS", "1");
        // 기사 본문의 '@경로'를 그 파일의 내용으로 펼치지 않고 글자 그대로 보낸다
        environment.put("CLAUDE_CODE_DISABLE_ATTACHMENTS", "1");
        return environment;
    }

    /**
     * CLI의 출력에서 답을 읽는다. 답 메시지(type이 assistant)와 맨 끝 결과(type이 result)만 본다.
     * <ul>
     *   <li>답이 길이 제한에 걸리면 CLI는 스스로 이어 쓰게 하고(세 번까지), 결과의 글에는 마지막 조각만 담는다.
     *       그래서 이어 썼으면(OVER_LIMIT이나 max_output_tokens 오류) 첫 조각만 쓰고 잘렸다고 돌려준다.
     *       API가 길이 제한에서 끊어 준 답과 같은 모양이다. 생각만 하다 제한에 걸렸으면 첫 조각이 빈 글이다.</li>
     *   <li>생각만 하고 글이 없어 다시 물었으면(NO_TEXT) 다시 받은 답이 온전한 답이다. 그대로 쓴다.</li>
     *   <li>답을 받다가 연결이 끊겨 다시 물었으면(DISCONNECTED) 다시 받은 답은 끊긴 데부터 이어 쓴 조각이라 쓰지 않는다. 기사
     *       탓이 아니므로 API의 연결 실패처럼 다음에 다시 물을 실패로 넘긴다. 이미 길이 제한에 걸린 뒤였으면 첫 조각은
     *       온전히 받은 것이라 잘린 답으로 쓴다.</li>
     *   <li>안전 분류기가 답을 끊어 다시 물었으면 API처럼 거절로 돌려준다. 다시 받은 답은 사과나 이어 쓴 글일 수 있다.
     *       모르는 말로 다시 물었을 때도 어느 답이 온전한지 알 수 없어 거절로 돌려준다.</li>
     *   <li>CLI는 오류를 답 메시지 모양으로 낸다(error에 종류를 적고 글에 오류 말을 담는다). 길이 제한 말고 다른 오류가
     *       하나라도 있으면, 이어 쓰던 중이었든 결과가 is_error가 아니든 답으로 쓰지 않고 실패로 넘긴다.</li>
     *   <li>제한 시간을 넘겨 죽였으면(timedOut) 결과가 없다. CLI가 이미 다시 묻던 중이었으면 실패가 아니라 잘리거나 거절된
     *       답으로 돌려준다(그 기사의 시도로 세어져 같은 기사를 끝없이 다시 묻지 않는다). 아니면 다음에 다시 물을 실패다.</li>
     * </ul>
     */
    static ClaudeMessages.Reply read(CommandRunner.Finished finished) {
        JsonNode result = null;
        // 첫 조각: CLI가 이어 쓰라고 말하기(OVER_LIMIT) 전까지의 답
        List<String> firstPiece = new ArrayList<>();
        boolean continued = false;
        boolean askedForText = false;
        boolean disconnected = false;
        boolean stopped = false;
        Set<String> errors = new LinkedHashSet<>();
        for (String line : finished.stdout().split("\n")) {
            JsonNode event = event(line);
            String type = event.path("type").asString("");
            if (type.equals("result")) {
                result = event;
            } else if (type.equals("user")) {
                String asked = text(event.path("message"));
                if (asked.startsWith(OVER_LIMIT)) {
                    continued = true;
                } else if (asked.contains(NO_TEXT)) {
                    askedForText = true;
                } else if (asked.startsWith(DISCONNECTED)) {
                    disconnected = disconnected || !continued;
                } else {
                    stopped = true;
                }
            } else if (type.equals("assistant")) {
                String error = event.path("error").asString("");
                if (!error.isEmpty()) {
                    errors.add(error);
                } else if (!continued) {
                    // 생각 블록만 든 메시지는 글이 없다(CLI는 블록마다 assistant 줄을 따로 낸다)
                    String text = text(event.path("message"));
                    if (!text.isEmpty()) {
                        firstPiece.add(text);
                    }
                }
            }
        }
        // 길이 제한은 오류가 아니라 잘린 답이다. errors에는 그 밖의 오류만 남긴다
        boolean overLimit = errors.remove("max_output_tokens");
        boolean cutOff = continued || overLimit;
        if (result == null) {
            if (!errors.isEmpty()) {
                throw failure(errors, 0, "");
            }
            if (finished.timedOut() && stopped) {
                return new ClaudeMessages.Reply("", true, false);
            }
            if (finished.timedOut() && !disconnected && (cutOff || askedForText)) {
                return new ClaudeMessages.Reply(String.join("\n", firstPiece), false, true);
            }
            throw new Unavailable(finished.timedOut()
                    ? "Claude Code: did not finish in time"
                    : "Claude Code: ended without a result (exit code " + finished.exitCode() + ")", null);
        }
        String stop = result.path("stop_reason").asString("");
        String said = result.path("result").asString("");
        if (stop.equals("refusal")) {
            return new ClaudeMessages.Reply(said, true, false);
        }
        cutOff = cutOff || stop.equals("max_tokens");
        if (!errors.isEmpty() || (result.path("is_error").asBoolean(false) && !cutOff)) {
            throw failure(errors, result.path("api_error_status").asInt(0), said);
        }
        if (stopped) {
            return new ClaudeMessages.Reply("", true, false);
        }
        if (disconnected) {
            throw new Unavailable("Claude Code: connection lost mid-response", null);
        }
        if (cutOff) {
            return new ClaudeMessages.Reply(String.join("\n", firstPiece), false, true);
        }
        return new ClaudeMessages.Reply(said, false, false);
    }

    /**
     * @param errors 답 메시지에 적힌 오류 종류(길이 제한은 뺀 것). 비어 있으면 종류를 모르는 오류다
     * @param said   CLI가 남긴 오류 말
     */
    private static RuntimeException failure(Set<String> errors, int status, String said) {
        String kind = errors.isEmpty() ? "error" : String.join(",", errors);
        String reason = "Claude Code: " + kind + (said.isBlank() ? "" : ": " + clip(said));
        if (status == 401 || status == 403 || errors.stream().anyMatch(LOGIN_ERRORS::contains)) {
            return new Rejected("Claude Code rejected CLAUDE_CODE_OAUTH_TOKEN (" + (status > 0 ? status : kind) + ")",
                    reason, null);
        }
        return new Unavailable(reason, null);
    }

    /** JSON이 아닌 줄은 빈 객체로 본다(무시된다) */
    private static JsonNode event(String line) {
        try {
            JsonNode event = JSON.readTree(line);
            return event == null ? JSON.createObjectNode() : event;
        } catch (JacksonException e) {
            return JSON.createObjectNode();
        }
    }

    /** 메시지의 text 블록을 줄바꿈으로 잇는다(ClaudeApi와 같다) */
    private static String text(JsonNode message) {
        return StreamSupport.stream(message.path("content").spliterator(), false)
                .filter(block -> block.path("type").asString("").equals("text"))
                .map(block -> block.path("text").asString(""))
                .collect(Collectors.joining("\n"));
    }

    private static String clip(String text) {
        String oneLine = text.strip().replaceAll("\\s+", " ");
        return oneLine.length() <= MAX_REASON ? oneLine : oneLine.substring(0, MAX_REASON) + "…";
    }
}
