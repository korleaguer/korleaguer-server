package com.korleaguer.api.season;

import com.korleaguer.api.article.PostingSummary;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 성적표 '이번 겨울' 기사 순서 섞기(계산만, DB 없음). 기사를 DB에서 고르는 규칙은 app 모듈의 SeasonReportFinderNewsTest
 */
class SpreadPublishersTest {

    @Test
    @DisplayName("같은 언론사 기사가 이어지면 하루 안의 다른 언론사 기사를 앞으로 당긴다")
    void winterNewsDoesNotPutOnePublisherTwiceInARowWhenAnotherIsWithinADay() {
        // when
        // 이슈 #140: 김하성 기사 대부분이 한 언론사라 '이번 겨울' 앞 두 건이 한 언론사로 찼다
        List<PostingSummary.Headline> spread = SeasonReportFinder.spreadPublishers(List.of(
                headline("a1", "마이데일리", "2026-11-12T10:00:00Z"),
                headline("a2", "마이데일리", "2026-11-12T08:00:00Z"),
                headline("b1", "스포츠조선", "2026-11-12T01:00:00Z"),
                headline("a3", "마이데일리", "2026-11-11T09:00:00Z"),
                headline("a4", "마이데일리", "2026-11-09T09:00:00Z"),
                headline("b2", "스포츠조선", "2026-11-05T09:00:00Z")));

        // then
        // b1은 a2보다 하루 안이라 앞으로 오고, b2는 a4보다 나흘 늦어 제자리(늦은 순을 크게 흐트리지 않는다)
        assertThat(spread).extracting(PostingSummary.Headline::url)
                .containsExactly("a1", "b1", "a2", "a3", "a4", "b2");
    }

    private static PostingSummary.Headline headline(String url, String publisher, String publishedAt) {
        return new PostingSummary.Headline(url, url, publisher, Instant.parse(publishedAt));
    }
}
