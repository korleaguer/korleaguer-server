package com.korleaguer.news;

import com.korleaguer.config.NewsProperties;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.URI;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** 요약기 설정: 키가 없거나 모델 이름이 너무 길면 요약만 끈다(API는 뜬다) */
class NewsConfigTest {

    @Test
    @DisplayName("요약 키가 없으면 기사 요약을 끈다")
    void withoutAKeySummariesAreOff() {
        // when // then
        assertThat(new NewsConfig().summarizer("", model("claude-haiku-5-5"))).isSameAs(Summarizer.OFF);
    }

    @Test
    @DisplayName("요약 키와 모델을 주면 기사 요약을 켜고 요약 버전에 모델 이름을 넣는다")
    void aKeyAndAnOrdinaryModelTurnSummariesOn() {
        // when
        // 키로 요청하지는 않는다(만들기만 한다)
        Summarizer summarizer = new NewsConfig().summarizer("test-key", model("claude-haiku-5-5"));

        // then
        assertThat(summarizer).isInstanceOf(com.korleaguer.news.ClaudeSummarizer.class);
        assertThat(summarizer.version()).isEqualTo("claude-haiku-5-5/v5");
    }

    @Test
    @DisplayName("모델 이름이 너무 길면 기사 요약을 끈다")
    void aModelNameTooLongToRecordTurnsSummariesOffInsteadOfStoppingTheApi() {
        // when // then
        assertThat(new NewsConfig().summarizer("test-key", model("m".repeat(48)))).isSameAs(Summarizer.OFF);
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
