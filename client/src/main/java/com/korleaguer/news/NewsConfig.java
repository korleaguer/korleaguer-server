package com.korleaguer.news;

import com.anthropic.client.okhttp.AnthropicOkHttpClient;
import com.korleaguer.config.NewsProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;

import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.Optional;
import java.util.function.Supplier;

/** 기사 피드·사진을 받는 HTTP 연결(연결 5초·읽기 10초, 본문 2MB까지)과 예의 지키기(PoliteFetcher, 기사용·사진용 따로) */
@Configuration
public class NewsConfig {

    private static final Logger log = LoggerFactory.getLogger(NewsConfig.class);

    private static final int MAX_FEED_BYTES = 2 * 1024 * 1024;

    /** claude 실행 파일을 찾는 법. 테스트는 있는 것처럼·없는 것처럼 바꾼다 */
    private final Supplier<Optional<Path>> claudeCommand;

    public NewsConfig() {
        this(() -> ClaudeCli.find(System.getenv("PATH")));
    }

    NewsConfig(Supplier<Optional<Path>> claudeCommand) {
        this.claudeCommand = claudeCommand;
    }

    @Bean
    public HttpGetter newsHttpGetter(NewsProperties properties) {
        // 피드에 적힌 주소나 리다이렉트가 서버 안쪽을 가리켜도 요청하지 않는다(이슈 #550)
        return new PublicOnlyHttpGetter(new JdkHttpGetter(properties.userAgent(), Duration.ofSeconds(5),
                Duration.ofSeconds(10), MAX_FEED_BYTES));
    }

    /**
     * 기사에서 행선지로 거론된 구단을 고르는 분류기(이슈 #115). 요약기와 같은 자격 증명·모델을 쓰고, 없으면 끈다.
     */
    @Bean
    public DestinationTagger destinationTagger(@Value("${CLAUDE_CODE_OAUTH_TOKEN:}") String token,
                                               @Value("${ANTHROPIC_API_KEY:}") String apiKey,
                                               NewsProperties properties, Clock clock) {
        String model = properties.summaryModel();
        if (isBlank(token) && isBlank(apiKey)) {
            return DestinationTagger.OFF;
        }
        if (!ClaudeDestinationTagger.fitsRecord(model)) {
            log.error("news: korleaguer.news.summary-model '{}' is too long to record, destination tagging is off", model);
            return DestinationTagger.OFF;
        }
        // 요약기와 같은 이유로 오래 기다리지 않는다(30분마다 도는 수집 스레드)
        return backend(token, apiKey, Duration.ofSeconds(30))
                .<DestinationTagger>map(backend -> new ClaudeDestinationTagger(backend, model, clock))
                .orElse(DestinationTagger.OFF);
    }

    /** 기사 묶음에 이야기 이름을 붙이는 분류기(이슈 #618). 요약기와 같은 자격 증명·모델을 쓰고, 없으면 끈다 */
    @Bean
    public StoryNamer storyNamer(@Value("${CLAUDE_CODE_OAUTH_TOKEN:}") String token,
                                 @Value("${ANTHROPIC_API_KEY:}") String apiKey,
                                 NewsProperties properties, Clock clock) {
        String model = properties.summaryModel();
        if (isBlank(token) && isBlank(apiKey)) {
            return StoryNamer.OFF;
        }
        if (!ClaudeStoryNamer.fitsRecord(model)) {
            log.error("news: korleaguer.news.summary-model '{}' is too long to record, story naming is off", model);
            return StoryNamer.OFF;
        }
        // 한 번에 40건을 물어 답이 길다(시험에서 길면 80초). 요약기와 같은 60초를 준다(ClaudeCli는 세 배까지 기다린다)
        return backend(token, apiKey, Duration.ofSeconds(60))
                .<StoryNamer>map(backend -> new ClaudeStoryNamer(backend, model, clock))
                .orElse(StoryNamer.OFF);
    }

    /**
     * 하이라이트 영상 제목 번역기(이슈 #199). 요약기와 같은 자격 증명·모델을 쓰고, 없으면 끈다.
     * 수집 스레드에서 도는 일이라(ingest.HighlightTitleIngest, 이슈 #237) 30초만 기다리고 한 번만 다시 해 본다.
     */
    @Bean
    public HighlightTitleTranslator highlightTitleTranslator(@Value("${CLAUDE_CODE_OAUTH_TOKEN:}") String token,
                                                             @Value("${ANTHROPIC_API_KEY:}") String apiKey,
                                                             NewsProperties properties, Clock clock) {
        String model = properties.summaryModel();
        if (isBlank(token) && isBlank(apiKey)) {
            return HighlightTitleTranslator.OFF;
        }
        if (!ClaudeHighlightTitleTranslator.fitsRecord(model)) {
            log.error("news: korleaguer.news.summary-model '{}' is too long to record, highlight title translation is off",
                    model);
            return HighlightTitleTranslator.OFF;
        }
        return backend(token, apiKey, Duration.ofSeconds(30))
                .<HighlightTitleTranslator>map(backend -> new ClaudeHighlightTitleTranslator(backend, model, clock))
                .orElse(HighlightTitleTranslator.OFF);
    }

    /**
     * 기사 요약기. 서버 환경 변수(/srv/korleaguer/api.env)에 Claude에 물을 자격 증명이 있을 때만 켠다.
     * 없으면 요약도 기사 페이지 받기도 하지 않는다. 어느 자격 증명으로 묻는지는 backend가 정한다.
     */
    @Bean
    public Summarizer summarizer(@Value("${CLAUDE_CODE_OAUTH_TOKEN:}") String token,
                                 @Value("${ANTHROPIC_API_KEY:}") String apiKey,
                                 NewsProperties properties, Clock clock) {
        String model = properties.summaryModel();
        if (isBlank(token) && isBlank(apiKey)) {
            log.info("news: neither CLAUDE_CODE_OAUTH_TOKEN nor ANTHROPIC_API_KEY is set, article summaries are off");
            return Summarizer.OFF;
        }
        // 요약에 적을 판(모델/지시문 판)이 DB 칸에 들어가지 않으면 요약만 끈다(API 전체가 뜨지 않게 하지는 않는다)
        if (!ClaudeSummarizer.fitsRecord(model)) {
            log.error("news: korleaguer.news.summary-model '{}' is too long to record with the prompt version, article summaries are off",
                    model);
            return Summarizer.OFF;
        }
        // SDK 기본(10분 기다림, 두 번 다시 시도)은 30분마다 도는 수집 스레드를 너무 오래 잡는다
        Optional<ClaudeBackend> backend = backend(token, apiKey, Duration.ofSeconds(60));
        if (backend.isEmpty()) {
            return Summarizer.OFF;
        }
        log.info("news: article summaries are on, asking through {}", backend.get().getClass().getSimpleName());
        return new ClaudeSummarizer(backend.get(), model, clock);
    }

    /**
     * Claude에 묻는 길을 고른다.
     * <ol>
     *   <li>CLAUDE_CODE_OAUTH_TOKEN(Claude Code 로그인 토큰)이 있고 claude 명령이 있으면 Claude Code CLI로 묻는다.</li>
     *   <li>아니고 ANTHROPIC_API_KEY(Claude Console에서 만든 키)가 있으면 Claude API로 묻는다.</li>
     *   <li>둘 다 안 되면 비어 있다(기능을 끈다).</li>
     * </ol>
     *
     * @param timeout 요청 한 번을 기다리는 시간. 어느 길이든 한 번만 다시 시도한다
     */
    Optional<ClaudeBackend> backend(String token, String apiKey, Duration timeout) {
        if (!isBlank(token)) {
            Optional<Path> command = claudeCommand.get();
            if (command.isPresent()) {
                return Optional.of(new ClaudeCli(command.get(), token.trim(), timeout));
            }
            log.error("news: CLAUDE_CODE_OAUTH_TOKEN is set but the claude command is not on PATH{}",
                    isBlank(apiKey) ? "" : ", asking through ANTHROPIC_API_KEY instead");
        }
        if (isBlank(apiKey)) {
            return Optional.empty();
        }
        return Optional.of(new ClaudeApi(AnthropicOkHttpClient.builder()
                .apiKey(apiKey.trim())
                .timeout(timeout)
                .maxRetries(1)
                .build()));
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    /** 앞부분만 쓰는 출처(AI에 보내지 않음)용. robots.txt는 우리 수집기 이름으로 본다 */
    @Bean
    @Primary
    public PoliteFetcher politeFetcher(HttpGetter newsHttpGetter, NewsProperties properties, Clock clock) {
        return new PoliteFetcher(newsHttpGetter, properties.robotsAgents(), clock, NewsConfig::sleep);
    }

    /** AI 요약 출처(preview: ai)용. 우리 이름과 Claude 계열 이름이 모두 허용된 곳만 받는다 */
    @Bean
    public PoliteFetcher aiFetcher(HttpGetter newsHttpGetter, NewsProperties properties, Clock clock) {
        return new PoliteFetcher(newsHttpGetter, properties.aiAgents(), clock, NewsConfig::sleep);
    }

    /**
     * 사진(PhotoStore)용. 사람이 고른 사진 주소만 받으므로, robots.txt가 401·403이면(그림 말고는 다 막는 사진 서버)
     * 표준(RFC 9309)대로 'robots.txt 없음'으로 본다. 사진 자체가 403이면 그 사이트를 하루 쉬는 것은 같다.
     */
    @Bean
    public PoliteFetcher photoFetcher(HttpGetter newsHttpGetter, NewsProperties properties, Clock clock) {
        return new PoliteFetcher(newsHttpGetter, properties.robotsAgents(), clock, NewsConfig::sleep, false);
    }

    private static void sleep(Duration duration) {
        try {
            Thread.sleep(duration);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted while waiting between requests", e);
        }
    }
}
