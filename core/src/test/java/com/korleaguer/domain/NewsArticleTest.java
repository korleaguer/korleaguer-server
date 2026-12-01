package com.korleaguer.domain;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;

/** 기사 첫머리·대표 사진을 비어 있는 칸에만 채우는 규칙 */
class NewsArticleTest {

    private static final Instant AT = Instant.parse("2026-11-10T00:00:00Z");

    @Test
    @DisplayName("첫머리와 사진이 비어 있으면 받은 값으로 채우고 채웠다고 알린다")
    void emptyLeadAndImageAreFilled() {
        // given
        NewsArticle article = article();

        // when
        boolean filled = article.fillIfEmpty("노시환이 협상을 시작했다.", "https://img.example.kr/1.jpg");

        // then
        assertThat(filled).isTrue();
        assertThat(article.getLeadText()).isEqualTo("노시환이 협상을 시작했다.");
        assertThat(article.getImageUrl()).isEqualTo("https://img.example.kr/1.jpg");
    }

    @Test
    @DisplayName("이미 있는 첫머리와 사진은 새 값으로 바꾸지 않고 채운 것이 없다고 알린다")
    void existingLeadAndImageAreKept() {
        // given
        NewsArticle article = article();
        article.fillIfEmpty("처음 받은 첫머리", "https://img.example.kr/first.jpg");

        // when
        boolean filled = article.fillIfEmpty("나중 첫머리", "https://img.example.kr/later.jpg");

        // then
        assertThat(filled).isFalse();
        assertThat(article.getLeadText()).isEqualTo("처음 받은 첫머리");
        assertThat(article.getImageUrl()).isEqualTo("https://img.example.kr/first.jpg");
    }

    @Test
    @DisplayName("사진만 받으면 사진만 채우고 첫머리는 비워 둔다")
    void onlyTheGivenFieldIsFilled() {
        // given
        NewsArticle article = article();

        // when
        boolean filled = article.fillIfEmpty(null, "https://img.example.kr/1.jpg");

        // then
        assertThat(filled).isTrue();
        assertThat(article.getLeadText()).isNull();
        assertThat(article.getImageUrl()).isEqualTo("https://img.example.kr/1.jpg");
    }

    @Test
    @DisplayName("받은 값이 모두 없으면 있던 첫머리와 사진을 지우지 않고 채운 것이 없다고 알린다")
    void nothingGivenKeepsExistingValues() {
        // given
        NewsArticle article = article();
        article.fillIfEmpty("처음 받은 첫머리", "https://img.example.kr/first.jpg");

        // when
        boolean filled = article.fillIfEmpty(null, null);

        // then
        assertThat(filled).isFalse();
        assertThat(article.getLeadText()).isEqualTo("처음 받은 첫머리");
        assertThat(article.getImageUrl()).isEqualTo("https://img.example.kr/first.jpg");
    }

    @Test
    @DisplayName("기사 페이지를 읽으면 피드가 채운 첫머리는 그대로 두고 빈 사진만 채운다")
    void pageReadKeepsFeedLeadAndFillsMissingImage() {
        // given
        NewsArticle article = article();
        article.fillIfEmpty("피드 첫머리", null);

        // when
        article.pageRead("페이지 설명", "https://img.example.kr/og.jpg", AT);

        // then
        assertThat(article.getLeadText()).isEqualTo("피드 첫머리");
        assertThat(article.getImageUrl()).isEqualTo("https://img.example.kr/og.jpg");
        assertThat(article.getPageReadAt()).isEqualTo(AT);
    }

    private static NewsArticle article() {
        return new NewsArticle("노시환", "https://news.example.kr/1", "h1", "노시환 MLB 소식", "마이데일리", AT, AT);
    }
}
