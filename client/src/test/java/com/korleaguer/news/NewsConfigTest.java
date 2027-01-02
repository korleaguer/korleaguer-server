package com.korleaguer.news;

import com.korleaguer.config.NewsProperties;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** 요약기 설정: 자격 증명이 없거나 모델 이름이 너무 길면 요약만 끈다(API는 뜬다). 로그인 토큰과 API 키 중 무엇으로 물을지 고른다 */
class NewsConfigTest {

    private static final Clock CLOCK = Clock.systemUTC();
    private static final Duration TIMEOUT = Duration.ofSeconds(60);

    /** claude 명령이 설치된 서버 */
    private final NewsConfig withClaude = new NewsConfig(() -> Optional.of(Path.of("/usr/bin/claude")));
    /** claude 명령이 없는 서버(로컬 개발 등) */
    private final NewsConfig withoutClaude = new NewsConfig(Optional::empty);

    @Test
    @DisplayName("로그인 토큰도 API 키도 없으면 기사 요약·행선지 고르기·이야기 이름·제목 번역을 모두 끈다")
    void withoutAnyCredentialEveryFeatureIsOff() {
        // when // then
        assertThat(withClaude.summarizer("", " ", model("claude-haiku-5-5"), CLOCK)).isSameAs(Summarizer.OFF);
        assertThat(withClaude.destinationTagger("", null, model("claude-haiku-5-5"), CLOCK)).isSameAs(DestinationTagger.OFF);
        assertThat(withClaude.storyNamer("", null, model("claude-haiku-5-5"), CLOCK)).isSameAs(StoryNamer.OFF);
        assertThat(withClaude.highlightTitleTranslator(null, "", model("claude-haiku-5-5"), CLOCK))
                .isSameAs(HighlightTitleTranslator.OFF);
    }

    @Test
    @DisplayName("API 키와 모델을 주면 기사 요약을 켜고 요약 버전에 모델 이름을 넣는다")
    void aKeyAndAnOrdinaryModelTurnSummariesOn() {
        // when
        // 키로 요청하지는 않는다(만들기만 한다)
        Summarizer summarizer = withoutClaude.summarizer("", "test-key", model("claude-haiku-5-5"), CLOCK);

        // then
        assertThat(summarizer).isInstanceOf(com.korleaguer.news.ClaudeSummarizer.class);
        assertThat(summarizer.version()).isEqualTo("claude-haiku-5-5/v6");
    }

    @Test
    @DisplayName("로그인 토큰만 주어도 네 기능을 켜고, 요약 버전은 API 키로 물을 때와 같다")
    void aLoginTokenAloneTurnsEveryFeatureOnWithTheSameSummaryVersion() {
        // when
        // 토큰으로 요청하지는 않는다(만들기만 한다)
        Summarizer summarizer = withClaude.summarizer("test-token", "", model("claude-haiku-5-5"), CLOCK);
        DestinationTagger tagger = withClaude.destinationTagger("test-token", "", model("claude-haiku-5-5"), CLOCK);
        StoryNamer namer = withClaude.storyNamer("test-token", "", model("claude-haiku-5-5"), CLOCK);
        HighlightTitleTranslator translator = withClaude.highlightTitleTranslator("test-token", "",
                model("claude-haiku-5-5"), CLOCK);

        // then
        assertThat(summarizer.enabled()).isTrue();
        assertThat(summarizer.version()).isEqualTo("claude-haiku-5-5/v6");
        assertThat(tagger.enabled()).isTrue();
        assertThat(namer.enabled()).isTrue();
        assertThat(translator.enabled()).isTrue();
    }

    @Test
    @DisplayName("로그인 토큰이 있고 claude 명령이 있으면 API 키가 함께 있어도 Claude Code CLI로 묻는다")
    void aLoginTokenWithTheClaudeCommandAsksThroughTheCliEvenWhenAKeyIsAlsoSet() {
        // when // then
        assertThat(withClaude.backend(" test-token ", "", TIMEOUT)).get().isInstanceOf(ClaudeCli.class);
        assertThat(withClaude.backend("test-token", "test-key", TIMEOUT)).get().isInstanceOf(ClaudeCli.class);
    }

    @Test
    @DisplayName("로그인 토큰이 없으면 claude 명령이 있어도 API 키로 묻는다")
    void withoutALoginTokenTheKeyIsUsedEvenWhenTheClaudeCommandIsThere() {
        // when // then
        assertThat(withClaude.backend("", "test-key", TIMEOUT)).get().isInstanceOf(ClaudeApi.class);
        assertThat(withClaude.backend(null, "test-key", TIMEOUT)).get().isInstanceOf(ClaudeApi.class);
    }

    @Test
    @DisplayName("로그인 토큰이 있어도 claude 명령이 없으면 API 키로 묻고, 키도 없으면 끈다")
    void aLoginTokenWithoutTheClaudeCommandFallsBackToTheKeyOrTurnsOff() {
        // when // then
        assertThat(withoutClaude.backend("test-token", "test-key", TIMEOUT)).get().isInstanceOf(ClaudeApi.class);
        assertThat(withoutClaude.backend("test-token", "", TIMEOUT)).isEmpty();
        assertThat(withoutClaude.summarizer("test-token", "", model("claude-haiku-5-5"), CLOCK)).isSameAs(Summarizer.OFF);
        assertThat(withoutClaude.destinationTagger("test-token", "", model("claude-haiku-5-5"), CLOCK))
                .isSameAs(DestinationTagger.OFF);
        assertThat(withoutClaude.storyNamer("test-token", "", model("claude-haiku-5-5"), CLOCK)).isSameAs(StoryNamer.OFF);
        assertThat(withoutClaude.highlightTitleTranslator("test-token", "", model("claude-haiku-5-5"), CLOCK))
                .isSameAs(HighlightTitleTranslator.OFF);
    }

    @Test
    @DisplayName("모델 이름이 너무 길면 기사 요약과 이야기 이름을 끈다")
    void aModelNameTooLongToRecordTurnsSummariesOffInsteadOfStoppingTheApi() {
        // when // then
        assertThat(withoutClaude.summarizer("", "test-key", model("m".repeat(48)), CLOCK)).isSameAs(Summarizer.OFF);
        assertThat(withClaude.summarizer("test-token", "", model("m".repeat(48)), CLOCK)).isSameAs(Summarizer.OFF);
        assertThat(withoutClaude.storyNamer("", "test-key", model("m".repeat(48)), CLOCK)).isSameAs(StoryNamer.OFF);
    }

    @Test
    @DisplayName("기사·사진을 받는 연결은 서버 안쪽 주소로 요청하지 않는다")
    void theNewsConnectionNeverRequestsAnAddressInsideTheServer() {
        // given
        HttpGetter getter = new NewsConfig().newsHttpGetter(
                new NewsProperties(true, "korleaguer-test", null, List.of(), List.of(), List.of(), "claude-haiku-5-5"));

        // when // then
        assertThatThrownBy(() -> getter.get(URI.create("http://127.0.0.1:1/"), Map.of()))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("not a public address");
    }

    /** 요약 모델만 채운 기사 설정 */
    private static NewsProperties model(String summaryModel) {
        return new NewsProperties(true, null, null, List.of(), List.of(), List.of(), summaryModel);
    }
}
