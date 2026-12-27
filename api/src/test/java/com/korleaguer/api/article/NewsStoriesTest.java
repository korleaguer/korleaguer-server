package com.korleaguer.api.article;

import com.korleaguer.domain.NewsArticle;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** 뉴스 탭 알약에 올릴 이야기 고르기(이슈 #618) */
class NewsStoriesTest {

    private static final Instant T0 = Instant.parse("2026-12-27T00:00:00Z");

    private final List<NewsArticle> articles = new ArrayList<>();

    @Test
    @DisplayName("기사가 세 건이면 이야기에 올리고 두 건이면 올리지 않는다")
    void aStoryNeedsThreeArticles() {
        // given
        story("키움 복귀설", 3, T0);
        story("송성문 트레이드설", 2, T0);
        story(null, 5, T0);

        // when // then
        assertThat(NewsStories.top(articles)).containsExactly(new NewsStory("키움 복귀설", 3));
    }

    @Test
    @DisplayName("같은 글을 여러 언론사가 실은 것은 한 건으로 센다")
    void copiesOfOneArticleCountOnce() {
        // given
        story("키움 복귀설", 2, T0);
        add("키움 복귀설", "키움 복귀설 0", T0.plusSeconds(60)); // 앞 기사와 제목이 같은 사본
        story("다저스 토로 영입", 3, T0);
        add("다저스 토로 영입", "다저스 토로 영입 0", T0.plusSeconds(60));

        // when // then
        assertThat(NewsStories.top(articles)).containsExactly(new NewsStory("다저스 토로 영입", 3));
    }

    @Test
    @DisplayName("기사가 많은 이야기부터, 같으면 가장 최근 기사가 있는 이야기부터 여섯 개까지 놓는다")
    void theBiggestThenTheMostRecentSixAreShown() {
        // given
        story("이야기 하나", 3, T0);
        story("이야기 둘째", 3, T0.plusSeconds(3600));
        story("이야기 셋째", 5, T0.minusSeconds(3600));
        story("이야기 넷째", 4, T0);
        story("이야기 다섯", 4, T0.plusSeconds(3600));
        story("이야기 여섯", 6, T0);
        story("이야기 일곱", 3, T0.plusSeconds(7200));

        // when // then
        assertThat(NewsStories.top(articles)).extracting(NewsStory::name).containsExactly(
                "이야기 여섯", "이야기 셋째", "이야기 다섯", "이야기 넷째", "이야기 일곱", "이야기 둘째");
    }

    /** 제목이 서로 다른 기사 count건을 latest부터 1분씩 앞으로 둔다 */
    private void story(String story, int count, Instant latest) {
        for (int i = 0; i < count; i++) {
            add(story, story + " " + i, latest.minusSeconds(60L * i));
        }
    }

    private void add(String story, String title, Instant at) {
        int n = articles.size();
        NewsArticle article = new NewsArticle("김혜성", "https://news.example/" + n, "h" + n, title, "언론사" + n, at, at);
        article.storyNamed("fake/s1", story);
        articles.add(article);
    }
}
