package com.korleaguer.ingest;

import com.korleaguer.config.DataMode;
import com.korleaguer.domain.NewsArticle;
import com.korleaguer.domain.NewsArticleRepository;
import com.korleaguer.news.StoryNamer;
import com.korleaguer.news.Summarizer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 며칠 동안 여러 기사가 따라가는 한 사건('키움 복귀설', '다저스 토로 영입')의 이름을 기사마다 붙인다(StoryNamer, 이슈 #618).
 * 뉴스 탭 맨 위 알약이 이 이름을 센다. NewsScheduler가 거론 구단 고르기(NewsTagger) 다음에 부른다.
 * <ul>
 *   <li>제목 BATCH건씩 한 번에 묻고, 최근에 쓴 이름(KNOWN_WINDOW)을 함께 준다. 낸 순서대로 붙여야 앞 기사의 이름을 뒤 기사가
 *       이어 쓴다.</li>
 *   <li>한 기사만으로는 이야기가 아니다('없음'). 새 기사를 물을 때 최근의 '없음' 기사(RECONSIDER)도 다시 보내, 둘째 기사가 나온
 *       사건이 이야기가 되게 한다. 이미 이름이 붙은 기사는 다시 묻지 않는다.</li>
 *   <li>지시문 판이 바뀌면 최근 OLDEST 기사를 오래된 것부터 다시 붙인다. 새 이름을 받을 때까지 옛 이름을 그대로 둔다.</li>
 *   <li>AI 서비스가 답하지 못하면 이번 차례를 멈추고 다음 차례에 다시 한다(세지 않는다). 답에 줄이 없는 기사는 MAX_ATTEMPTS번까지만
 *       다시 해 본다.</li>
 *   <li>묶음 답을 통째로 읽지 못하면(거절, 길이 제한에 잘림) 반씩 나눠 다시 묻는다. 제목 하나 탓에 함께 물은 기사들까지 실패로
 *       세지 않는다.</li>
 *   <li>주인공이 아닌 기사와 숨긴 기사는 붙이지 않는다. 샘플 모드에서는 하지 않는다.</li>
 * </ul>
 */
@Component
public class NewsStoryTagger {

    private static final Logger log = LoggerFactory.getLogger(NewsStoryTagger.class);

    /** 한 번에 물을 기사 수 */
    static final int BATCH = 40;
    /** 한 차례에 이름을 붙일 기사 수. 판이 바뀌면 최근 OLDEST 기사(약 250건)를 한 차례에 다시 붙일 수 있게 둔다 */
    static final int PER_RUN = 400;
    static final int MAX_ATTEMPTS = 3;
    /** 알약은 최근 7일만 센다. 그 앞부터 이어진 이야기의 이름을 알 수 있게 넉넉히 붙인다 */
    static final Duration OLDEST = Duration.ofDays(14);
    /** 이 안에 기사가 붙은 이름을 '이미 있는 이야기'로 준다(묶음에서 가장 늦은 기사 기준) */
    static final Duration KNOWN_WINDOW = Duration.ofDays(10);
    /** '이미 있는 이야기' 수 상한(많은 순) */
    static final int MAX_KNOWN = 30;
    /** 이 안에 나온 '없음' 기사는 새 기사와 함께 다시 본다 */
    static final Duration RECONSIDER = Duration.ofDays(3);

    /**
     * 묶음 하나에서 통째로 읽지 못한 답이 이보다 많으면 제목 탓이 아니라고 보고 이번 차례를 멈춘다(남은 기사는 세지 않는다).
     * 40줄 가운데 한 줄 탓이면 40·20·10·5·3·2줄에서 여섯 번 만에 그 줄만 남는다
     */
    static final int MAX_UNREAD = 6;

    private final NewsArticleRepository articles;
    private final StoryNamer namer;
    private final DataMode dataMode;
    private final Clock clock;
    private final NewsWriteLock running;

    public NewsStoryTagger(NewsArticleRepository articles, StoryNamer namer, DataMode dataMode, Clock clock,
                           NewsWriteLock running) {
        this.articles = articles;
        this.namer = namer;
        this.dataMode = dataMode;
        this.clock = clock;
        this.running = running;
    }

    /** 이야기를 본 새 기사 수('없음'도 센다) */
    public int tag() {
        if (dataMode == DataMode.SAMPLE || !namer.enabled()) {
            return 0;
        }
        running.lock();
        try {
            return tagNow();
        } finally {
            running.unlock();
        }
    }

    private int tagNow() {
        Instant now = clock.instant();
        String version = namer.version();
        List<NewsArticle> todo = articles.findToNameStory(version, MAX_ATTEMPTS, NewsTagger.MAX_ATTEMPTS,
                now.minus(OLDEST), PageRequest.of(0, PER_RUN));
        int done = 0;
        for (int from = 0; from < todo.size(); from += BATCH) {
            List<NewsArticle> fresh = todo.subList(from, Math.min(from + BATCH, todo.size()));
            try {
                done += nameBatch(fresh, version, now);
            } catch (Summarizer.Failure e) {
                log.warn("news: could not name stories, trying again next run: {}", e.getMessage());
                break;
            }
        }
        if (done > 0) {
            log.info("news: looked for the story of {} article(s)", done);
        }
        return done;
    }

    /** 새 기사 fresh와, 자리가 남으면 최근의 '없음' 기사를 한 번에 묻고 저장한다. 답을 읽은 새 기사 수 */
    private int nameBatch(List<NewsArticle> fresh, String version, Instant now) {
        List<NewsArticle> batch = new ArrayList<>(fresh);
        if (batch.size() < BATCH) {
            batch.addAll(articles.findWithoutStory(version, now.minus(RECONSIDER), PageRequest.of(0, BATCH - batch.size())));
        }
        batch.sort(Comparator.comparing(NewsArticle::getPublishedAt).thenComparing(NewsArticle::getId));
        // 여러 선수에 걸린 같은 기사(주소가 같다)는 한 줄로 묻고 같은 이름을 붙인다
        Map<String, List<NewsArticle>> byUrl = new LinkedHashMap<>();
        batch.forEach(a -> byUrl.computeIfAbsent(a.getUrl(), k -> new ArrayList<>()).add(a));
        Deque<List<List<NewsArticle>>> toAsk = new ArrayDeque<>();
        toAsk.add(List.copyOf(byUrl.values()));
        int done = 0;
        int unread = 0;
        while (!toAsk.isEmpty()) {
            List<List<NewsArticle>> lines = toAsk.pop();
            if (lines.stream().flatMap(List::stream).noneMatch(fresh::contains)) {
                continue; // 나눈 반쪽에 새 기사가 없다
            }
            Map<Integer, Optional<String>> named = ask(lines, version);
            if (named.isEmpty() && lines.size() > 1) {
                if (++unread > MAX_UNREAD) {
                    throw new Summarizer.Failure("the answers could not be read", null);
                }
                int half = (lines.size() + 1) / 2;
                toAsk.push(lines.subList(half, lines.size()));
                toAsk.push(lines.subList(0, half)); // 오래된 쪽부터
                continue;
            }
            done += save(lines, named, fresh, version);
        }
        return done;
    }

    /** 한 줄에 기사 하나(같은 주소의 기사들)씩 묻는다. 줄 번호(0부터) → 이름. 답을 통째로 읽지 못하면 비어 있다 */
    private Map<Integer, Optional<String>> ask(List<List<NewsArticle>> lines, String version) {
        List<StoryNamer.Headline> headlines = lines.stream()
                .map(same -> new StoryNamer.Headline(same.stream().map(NewsArticle::getSubject).distinct().toList(),
                        title(same.getFirst())))
                .toList();
        List<StoryNamer.KnownStory> known = known(version, lines.getLast().getFirst().getPublishedAt().minus(KNOWN_WINDOW));
        return namer.name(known, headlines);
    }

    /** 답을 저장한다. 답을 읽은 새 기사 수 */
    private int save(List<List<NewsArticle>> lines, Map<Integer, Optional<String>> named, List<NewsArticle> fresh,
                     String version) {
        List<NewsArticle> changed = new ArrayList<>();
        int done = 0;
        for (int i = 0; i < lines.size(); i++) {
            Optional<String> story = named.get(i);
            for (NewsArticle article : lines.get(i)) {
                boolean isFresh = fresh.contains(article);
                if (story != null) {
                    article.storyNamed(version, story.orElse(null));
                    done += isFresh ? 1 : 0;
                } else if (isFresh) {
                    article.storyFailed(version);
                } else {
                    continue; // 다시 본 '없음' 기사의 줄이 빠졌으면 '없음' 그대로 둔다
                }
                changed.add(article);
            }
        }
        articles.saveAll(changed);
        return done;
    }

    /** since 뒤의 기사에 붙은 이름(많은 순, 최대 MAX_KNOWN개)과 그 이야기의 첫 기사 제목 */
    private List<StoryNamer.KnownStory> known(String version, Instant since) {
        Map<String, List<NewsArticle>> byStory = new LinkedHashMap<>();
        articles.findWithStory(version, since)
                .forEach(a -> byStory.computeIfAbsent(a.getStory(), k -> new ArrayList<>()).add(a));
        return byStory.entrySet().stream()
                .map(e -> new StoryNamer.KnownStory(e.getKey(),
                        (int) e.getValue().stream().map(NewsArticle::getUrl).distinct().count(),
                        title(e.getValue().getFirst())))
                .sorted(Comparator.comparingInt(StoryNamer.KnownStory::count).reversed())
                .limit(MAX_KNOWN)
                .toList();
    }

    /** 영어 기사는 한국어 제목 */
    private static String title(NewsArticle article) {
        return article.getTitleKo() == null ? article.getTitle() : article.getTitleKo();
    }
}
