package com.korleaguer.api.article;

import com.korleaguer.domain.NewsArticle;

import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/** 뉴스 탭 맨 위 알약에 올릴 이야기를 고른다(이슈 #618). 이름은 수집이 붙여 둔 것이다(NewsArticle.story) */
final class NewsStories {

    /** 보이는 이야기 수 */
    static final int SHOWN = 6;
    /** 이보다 적은 이야기는 보이지 않는다. 넘는 것이 없으면 알약 줄도 없다(억지로 채우지 않는다) */
    static final int MIN_COUNT = 3;
    /** 이 안에 나온 기사만 센다(같은 시각 포함) */
    static final Duration WINDOW = Duration.ofDays(7);

    private NewsStories() {
    }

    /** 최근 기사에 붙은 이야기 가운데 줄 수가 많은 순(같으면 가장 최근 기사가 늦은 순) 최대 SHOWN개 */
    static List<NewsStory> top(List<NewsArticle> recent) {
        Map<String, List<NewsArticle>> byStory = recent.stream()
                .filter(a -> a.getStory() != null)
                .collect(Collectors.groupingBy(NewsArticle::getStory));
        return byStory.entrySet().stream()
                .map(e -> new Counted(new NewsStory(e.getKey(), SameArticles.group(e.getValue()).size()), latest(e.getValue())))
                .filter(c -> c.story().count() >= MIN_COUNT)
                .sorted(Comparator.comparingInt((Counted c) -> c.story().count())
                        .thenComparing(Counted::latest)
                        .reversed())
                .limit(SHOWN)
                .map(Counted::story)
                .toList();
    }

    private record Counted(NewsStory story, Instant latest) {
    }

    private static Instant latest(List<NewsArticle> articles) {
        return articles.stream().map(NewsArticle::getPublishedAt).max(Comparator.naturalOrder()).orElseThrow();
    }
}
