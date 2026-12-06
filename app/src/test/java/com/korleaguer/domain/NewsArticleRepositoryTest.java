package com.korleaguer.domain;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.domain.PageRequest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 다시 요약할 기사 고르기(findOutdatedSummaries): 지금과 다른 판으로 요약했고, 시도가 남고, 오래되지 않은 기사만.
 * 기사 페이지가 같은 글을 찾는 범위 읽기(findPublishedBetween): 그 선수의, 양 끝을 포함한 시각 범위의 기사를 낸 순으로
 * 보일 기사만 최근 순(findLatestShown, 요약 기사는 findLatestSummarized): 그 언론사들의, 관계없다고 판정되지 않은 기사만
 */
@SpringBootTest
@ActiveProfiles("test")
@Transactional
class NewsArticleRepositoryTest {

    private static final String CURRENT = "claude-haiku-5-5/v2";
    private static final Instant SINCE = Instant.parse("2026-10-01T00:00:00Z");

    @Autowired
    private NewsArticleRepository news;

    @Test
    @DisplayName("옛 방식으로 요약했고 다시 해 볼 수 있는 기사만 최근 순으로 고른다")
    void outdatedSummariesAreTheOnesFromAnotherPromptThatCanStillBeRedone() {
        // given
        summarized("https://a.example/1", "마이데일리", "claude-haiku-5-5", "2026-11-10T00:00:00Z"); // 옛 판
        summarized("https://a.example/2", "마이데일리", null, "2026-11-09T00:00:00Z"); // 판을 적지 않은 요약
        summarized("https://a.example/3", "마이데일리", CURRENT, "2026-11-08T00:00:00Z"); // 지금 판
        summarized("https://a.example/4", "마이데일리", "claude-haiku-5-5", "2026-09-01T00:00:00Z"); // 너무 오래됨
        summarized("https://a.example/5", "다른 언론사", "claude-haiku-5-5", "2026-11-10T00:00:00Z"); // 요약하지 않는 출처
        NewsArticle gaveUp = summarized("https://a.example/6", "마이데일리", "claude-haiku-5-5", "2026-11-07T00:00:00Z");
        for (int i = 0; i < 3; i++) {
            gaveUp.enrichFailed(Instant.parse("2026-11-12T00:00:00Z")); // 다시 요약하다 세 번 실패
        }
        news.save(new NewsArticle("노시환", "https://a.example/7", "h7", "노시환 소식", "마이데일리",
                Instant.parse("2026-11-11T00:00:00Z"), Instant.parse("2026-11-11T00:10:00Z"))); // 아직 요약 없음

        // when
        List<NewsArticle> found = news.findOutdatedSummaries(List.of("마이데일리"), CURRENT, 3, SINCE, PageRequest.of(0, 10));

        // then
        assertThat(found).extracting(NewsArticle::getUrl).containsExactly("https://a.example/1", "https://a.example/2");
    }

    @Test
    @DisplayName("요약이 없고 세 번 실패하지 않은 기사를 최근 순으로 고른다")
    void articlesToSummarizeHaveNoSummaryAndCanStillBeTried() {
        // given
        saved("노시환", "https://c.example/1", SINCE); // 딱 기준 시각
        saved("노시환", "https://c.example/2", SINCE.plusSeconds(60));
        saved("노시환", "https://c.example/3", SINCE.minusSeconds(1)); // 너무 오래됨
        summarized("https://c.example/4", "마이데일리", CURRENT, "2026-11-10T00:00:00Z"); // 이미 요약함
        failed("https://c.example/5", 2); // 한 번 더 해 볼 수 있다
        failed("https://c.example/6", 3); // 세 번 실패
        otherPublisher("https://c.example/7");

        // when
        List<NewsArticle> found = news.findToEnrich(List.of("마이데일리"), 3, SINCE, PageRequest.of(0, 10));

        // then
        assertThat(found).extracting(NewsArticle::getUrl)
                .containsExactly("https://c.example/5", "https://c.example/2", "https://c.example/1");

        // when // then
        assertThat(news.findToEnrich(List.of("마이데일리"), 3, SINCE, PageRequest.of(0, 1)))
                .extracting(NewsArticle::getUrl).containsExactly("https://c.example/5");
    }

    @Test
    @DisplayName("앞부분이나 사진이 없고 아직 읽어 보지 않은 기사만 최근 순으로 고른다")
    void articlesWhosePageIsStillNeededMissTheLeadOrThePhotoAndWereNeverRead() {
        // given
        saved("노시환", "https://d.example/1", SINCE); // 앞부분도 사진도 없음, 딱 기준 시각
        preview("https://d.example/2", "앞부분", null); // 사진만 없음
        preview("https://d.example/3", null, "https://img.example/3.jpg"); // 앞부분만 없음
        preview("https://d.example/4", "앞부분", "https://img.example/4.jpg"); // 둘 다 있음
        NewsArticle read = saved("노시환", "https://d.example/5", SINCE.plusSeconds(60));
        read.pageRead(null, null, SINCE.plusSeconds(120)); // 이미 읽어 봤다
        news.save(read);
        saved("노시환", "https://d.example/6", SINCE.minusSeconds(1)); // 너무 오래됨
        failed("https://d.example/7", 3); // 세 번 실패
        otherPublisher("https://d.example/8");

        // when
        List<NewsArticle> found = news.findNeedingPage(List.of("마이데일리"), 3, SINCE, PageRequest.of(0, 10));

        // then
        assertThat(found).extracting(NewsArticle::getUrl)
                .containsExactly("https://d.example/3", "https://d.example/2", "https://d.example/1"); // 최근 순, 같으면 나중 것부터
    }

    @Test
    @DisplayName("그 선수의 기사를 기간 양 끝까지 포함해 먼저 낸 순으로 찾는다")
    void publishedBetweenIsThatPlayersArticlesInTheRangeWithBothEndsInPublishingOrder() {
        // given
        // SameArticles는 정확히 NEAR 떨어진 기사도 같은 글로 볼 수 있어 범위의 양 끝도 읽어야 한다
        Instant from = Instant.parse("2026-11-10T00:00:00Z");
        Instant to = Instant.parse("2026-11-14T00:00:00Z");
        saved("노시환", "https://b.example/1", from.minusSeconds(1)); // 범위 앞
        saved("노시환", "https://b.example/2", to); // 끝
        saved("노시환", "https://b.example/3", from); // 처음
        saved("노시환", "https://b.example/4", Instant.parse("2026-11-12T00:00:00Z"));
        saved("이정후", "https://b.example/5", Instant.parse("2026-11-12T00:00:00Z")); // 다른 선수
        saved("노시환", "https://b.example/6", to.plusSeconds(1)); // 범위 뒤

        // when
        List<NewsArticle> found = news.findPublishedBetween("노시환", from, to);

        // then
        assertThat(found).extracting(NewsArticle::getUrl)
                .containsExactly("https://b.example/3", "https://b.example/4", "https://b.example/2");
    }

    @Test
    @DisplayName("보일 기사만 읽기는 그 언론사들의 기사 중 관계없다고 판정된 것만 빼고 최근 순으로 준다")
    void latestShownKeepsCollectedPublishersAndDropsOnlyOffTopic() {
        // given
        saved("노시환", "https://s.example/1", Instant.parse("2026-11-10T00:00:00Z")); // 아직 판정 안 함(보임)
        NewsArticle aboutHim = saved("노시환", "https://s.example/2", Instant.parse("2026-11-11T00:00:00Z"));
        aboutHim.destinationsTagged("v1", SINCE, false, null); // 주인공(보임)
        news.save(aboutHim);
        NewsArticle offTopic = saved("노시환", "https://s.example/3", Instant.parse("2026-11-12T00:00:00Z"));
        offTopic.destinationsTagged("v1", SINCE, true, null); // 주인공 아님(뺀다)
        news.save(offTopic);
        otherPublisher("https://s.example/4"); // 다른 언론사(뺀다)
        saved("이정후", "https://s.example/5", Instant.parse("2026-11-13T00:00:00Z")); // 다른 선수

        // when
        List<NewsArticle> found = news.findLatestShown("노시환", List.of("마이데일리"), PageRequest.of(0, 10));

        // then
        assertThat(found).extracting(NewsArticle::getUrl).containsExactly("https://s.example/2", "https://s.example/1");
    }

    @Test
    @DisplayName("이적 소식 읽기는 그 선수들의, 그 언론사들의, 기준 뒤에 나온, 종류가 있는 주인공 기사만 최근 순으로 준다")
    void moveNewsKeepsTaggedOnTopicArticlesOfThePlayers() {
        // given
        NewsArticle rumor = tagged("김혜성", "https://t.example/1", "2026-12-06T00:00:00Z", false, NewsArticle.MoveKind.TRADE_RUMOR);
        NewsArticle signed = tagged("김하성", "https://t.example/2", "2026-11-25T00:00:00Z", false, NewsArticle.MoveKind.SIGNED);
        tagged("김혜성", "https://t.example/3", "2026-12-05T00:00:00Z", false, null); // 이적 소식 아님
        tagged("김혜성", "https://t.example/4", "2026-12-04T00:00:00Z", true, NewsArticle.MoveKind.TRADE_RUMOR); // 주인공 아님
        tagged("김혜성", "https://t.example/5", "2026-09-04T00:00:00Z", false, NewsArticle.MoveKind.TRADE_RUMOR); // 기준 전
        tagged("노시환", "https://t.example/6", "2026-12-04T00:00:00Z", false, NewsArticle.MoveKind.SIGNED); // 다른 선수

        // when
        List<NewsArticle> found = news.findMoveNews(List.of("김혜성", "김하성"), List.of("마이데일리"), SINCE);

        // then
        assertThat(found).extracting(NewsArticle::getUrl).containsExactly(rumor.getUrl(), signed.getUrl());
    }

    private NewsArticle tagged(String subject, String url, String publishedAt, boolean offTopic, NewsArticle.MoveKind kind) {
        NewsArticle a = saved(subject, url, Instant.parse(publishedAt));
        a.destinationsTagged("v1", SINCE, offTopic, kind);
        return news.save(a);
    }

    @Test
    @DisplayName("요약 기사 읽기도 그 언론사들의 요약 기사 중 관계없다고 판정된 것만 뺀다")
    void latestSummarizedKeepsCollectedPublishersAndDropsOffTopic() {
        // given
        NewsArticle shown = summarized("https://m.example/1", "마이데일리", CURRENT, "2026-11-10T00:00:00Z");
        NewsArticle offTopic = summarized("https://m.example/2", "마이데일리", CURRENT, "2026-11-11T00:00:00Z");
        offTopic.destinationsTagged("v1", SINCE, true, null);
        news.save(offTopic);
        summarized("https://m.example/3", "다른 언론사", CURRENT, "2026-11-12T00:00:00Z");
        saved("노시환", "https://m.example/4", Instant.parse("2026-11-13T00:00:00Z")); // 요약 없음

        // when
        List<NewsArticle> found = news.findLatestSummarized("노시환", List.of("마이데일리"), PageRequest.of(0, 10));

        // then
        assertThat(found).extracting(NewsArticle::getUrl).containsExactly(shown.getUrl());
    }

    private NewsArticle saved(String subject, String url, Instant publishedAt) {
        return news.save(new NewsArticle(subject, url, "b" + url.substring(url.lastIndexOf('/') + 1), subject + " 소식",
                "마이데일리", publishedAt, publishedAt.plusSeconds(600)));
    }

    private void failed(String url, int times) {
        NewsArticle article = saved("노시환", url, SINCE.plusSeconds(3600));
        for (int i = 0; i < times; i++) {
            article.enrichFailed(SINCE.plusSeconds(7200));
        }
        news.save(article);
    }

    private void preview(String url, String lead, String image) {
        NewsArticle article = saved("노시환", url, SINCE.plusSeconds(3600));
        article.fillIfEmpty(lead, image);
        news.save(article);
    }

    private void otherPublisher(String url) {
        news.save(new NewsArticle("노시환", url, "o" + url.substring(url.lastIndexOf('/') + 1), "노시환 소식", "다른 언론사",
                SINCE.plusSeconds(3600), SINCE.plusSeconds(4000)));
    }

    private NewsArticle summarized(String url, String publisher, String version, String publishedAt) {
        NewsArticle article = new NewsArticle("노시환", url, "h" + url.substring(url.lastIndexOf('/') + 1), "노시환 소식",
                publisher, Instant.parse(publishedAt), Instant.parse(publishedAt).plusSeconds(600));
        article.enriched(null, null, "요약이다.", version, Instant.parse(publishedAt).plusSeconds(1200));
        return news.save(article);
    }
}
