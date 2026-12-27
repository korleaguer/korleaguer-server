package com.korleaguer.ingest;

import com.korleaguer.config.DataMode;
import com.korleaguer.domain.NewsArticle;
import com.korleaguer.domain.NewsArticleRepository;
import com.korleaguer.domain.NewsDestinationRepository;
import com.korleaguer.news.StoryNamer;
import com.korleaguer.news.Summarizer;
import com.korleaguer.support.CommittedDbTest;
import com.korleaguer.support.MutableClock;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/** 기사에 이야기 이름 붙이기(NewsStoryTagger, 이슈 #618): 붙일 기사, 이름 이어 쓰기, 다시 붙이기, 실패 처리 */
@CommittedDbTest
class NewsStoryTaggerTest {

    private static final Instant NOW = Instant.parse("2026-12-27T10:00:00Z");

    @Autowired
    private NewsArticleRepository articles;
    @Autowired
    private NewsDestinationRepository destinations;

    private final FakeNamer namer = new FakeNamer();

    @BeforeEach
    void emptyTables() {
        destinations.deleteAllInBatch();
        articles.deleteAllInBatch();
    }

    /** 제목마다 정해 둔 이름을 주는 분류기(정하지 않은 제목은 '없음'). 물은 것을 적어 둔다 */
    private static final class FakeNamer implements StoryNamer {
        final Map<String, String> stories = new HashMap<>();
        /** 답에서 줄이 빠지는 제목 */
        final Set<String> missing = new HashSet<>();
        /** 함께 물으면 답을 통째로 읽지 못하게 만드는 제목 */
        final Set<String> poison = new HashSet<>();
        final List<List<KnownStory>> known = new ArrayList<>();
        final List<List<Headline>> asked = new ArrayList<>();
        String version = "fake/s1";
        /** 이 횟수만큼 답한 뒤에는 서비스가 답하지 못한다 */
        int answersBeforeFailure = Integer.MAX_VALUE;

        @Override
        public boolean enabled() {
            return true;
        }

        @Override
        public Map<Integer, Optional<String>> name(List<KnownStory> known, List<Headline> headlines) {
            if (asked.size() >= answersBeforeFailure) {
                throw new Summarizer.Failure("한도 초과", null);
            }
            this.known.add(known);
            asked.add(headlines);
            Map<Integer, Optional<String>> out = new HashMap<>();
            if (headlines.stream().anyMatch(h -> poison.contains(h.title()))) {
                return out;
            }
            for (int i = 0; i < headlines.size(); i++) {
                String title = headlines.get(i).title();
                if (!missing.contains(title)) {
                    out.put(i, Optional.ofNullable(stories.get(title)));
                }
            }
            return out;
        }

        @Override
        public String version() {
            return version;
        }

        List<String> titles(int call) {
            return asked.get(call).stream().map(Headline::title).toList();
        }
    }

    private int tag() {
        return tag(DataMode.MLB, NOW);
    }

    private int tag(DataMode mode, Instant now) {
        return new NewsStoryTagger(articles, namer, mode, new MutableClock(now), new NewsWriteLock()).tag();
    }

    @Test
    @DisplayName("오래된 기사부터 물어 이름을 저장하고, 새 기사가 없으면 다시 묻지 않는다")
    void savesNamesInPublishedOrderAndDoesNotAskAgain() {
        // given
        NewsArticle second = tagged("김혜성", "토로 영입에 밀린 김혜성", NOW.minusSeconds(60));
        NewsArticle first = tagged("김혜성", "다저스, 토로 영입", NOW.minusSeconds(120));
        NewsArticle alone = tagged("김혜성", "김혜성 시상식 참석", NOW.minusSeconds(30));
        namer.stories.put("다저스, 토로 영입", "다저스 토로 영입");
        namer.stories.put("토로 영입에 밀린 김혜성", "다저스 토로 영입");

        // when
        int done = tag();
        int again = tag();

        // then
        assertThat(done).isEqualTo(3);
        assertThat(again).isZero();
        assertThat(namer.asked).hasSize(1);
        assertThat(namer.titles(0)).containsExactly("다저스, 토로 영입", "토로 영입에 밀린 김혜성", "김혜성 시상식 참석");
        assertThat(stored(first).getStory()).isEqualTo("다저스 토로 영입");
        assertThat(stored(second).getStory()).isEqualTo("다저스 토로 영입");
        assertThat(stored(second).getStoryModel()).isEqualTo("fake/s1");
        assertThat(stored(alone).getStory()).isNull();
        assertThat(stored(alone).getStoryModel()).isEqualTo("fake/s1");
    }

    @Test
    @DisplayName("주인공이 아닌 기사, 숨긴 기사, 주인공 판단을 기다리는 기사는 묻지 않고 판단을 포기한 기사는 묻는다")
    void skipsArticlesThatAreNotShownOrNotJudgedYet() {
        // given
        NewsArticle offTopic = article("이정후", "아역 배우 이정후", NOW.minusSeconds(60));
        offTopic.destinationsTagged("fake/m1", NOW, true, null);
        articles.save(offTopic);
        articles.hide(tagged("이정후", "숨긴 기사", NOW.minusSeconds(60)).getId(), NOW);
        article("이정후", "아직 판단하지 않은 기사", NOW.minusSeconds(60));
        failedTagging("두 번 실패한 기사", 2);
        failedTagging("판단을 포기한 기사", 3);

        // when
        tag();

        // then
        assertThat(namer.asked).hasSize(1);
        assertThat(namer.titles(0)).containsExactly("판단을 포기한 기사");
    }

    @Test
    @DisplayName("14일 전에 나온 기사까지 묻고 그보다 1초 오래된 기사는 묻지 않는다")
    void asksAboutFourteenDays() {
        // given
        tagged("이정후", "14일 된 기사", NOW.minus(Duration.ofDays(14)));
        tagged("이정후", "더 오래된 기사", NOW.minus(Duration.ofDays(14)).minusSeconds(1));

        // when
        tag();

        // then
        assertThat(namer.titles(0)).containsExactly("14일 된 기사");
    }

    @Test
    @DisplayName("41건이면 두 번에 나눠 묻고, 두 번째에는 첫 번째에 붙은 이름을 이미 있는 이야기로 준다")
    void theSecondBatchKnowsTheStoriesOfTheFirst() {
        // given
        for (int i = 0; i < 41; i++) {
            tagged("김혜성", "기사 " + i, NOW.minusSeconds(6000 - i));
        }
        namer.stories.put("기사 0", "다저스 토로 영입");
        namer.stories.put("기사 1", "키움 복귀설");
        namer.stories.put("기사 2", "키움 복귀설");

        // when
        int done = tag();

        // then
        assertThat(done).isEqualTo(41);
        assertThat(namer.known.get(0)).isEmpty();
        assertThat(namer.titles(0)).hasSize(40).startsWith("기사 0", "기사 1");
        assertThat(namer.titles(1)).endsWith("기사 40");
        assertThat(namer.known.get(1)).containsExactly(new StoryNamer.KnownStory("키움 복귀설", 2, "기사 1"),
                new StoryNamer.KnownStory("다저스 토로 영입", 1, "기사 0"));
    }

    @Test
    @DisplayName("이미 있는 이야기에는 새 기사보다 10일 안에 나온 기사의 이름만 준다")
    void knownStoriesComeFromTheLastTenDays() {
        // given
        namer.stories.put("10일 된 기사", "키움 복귀설");
        namer.stories.put("더 오래된 기사", "이정후 트레이드설");
        tagged("김혜성", "10일 된 기사", NOW.minus(Duration.ofDays(10)));
        tagged("김혜성", "더 오래된 기사", NOW.minus(Duration.ofDays(10)).minusSeconds(1));
        tag();
        tagged("김혜성", "새 기사", NOW);

        // when
        tag();

        // then
        assertThat(namer.known.get(1)).extracting(StoryNamer.KnownStory::name).containsExactly("키움 복귀설");
    }

    @Test
    @DisplayName("새 기사를 물을 때 사흘 안의 '없음' 기사도 다시 물어 둘째 기사가 나오면 이야기로 묶는다")
    void aLoneArticleJoinsTheStoryWhenASecondOneArrives() {
        // given
        NewsArticle lone = tagged("김혜성", "첫 기사", NOW.minus(Duration.ofDays(3)));
        tagged("김혜성", "사흘 넘은 기사", NOW.minus(Duration.ofDays(3)).minusSeconds(1));
        tag();
        assertThat(stored(lone).getStory()).isNull();
        NewsArticle second = tagged("김혜성", "둘째 기사", NOW);
        namer.stories.put("첫 기사", "다저스 토로 영입");
        namer.stories.put("둘째 기사", "다저스 토로 영입");

        // when
        int done = tag();

        // then
        assertThat(done).isEqualTo(1);
        assertThat(namer.titles(1)).containsExactly("첫 기사", "둘째 기사");
        assertThat(stored(lone).getStory()).isEqualTo("다저스 토로 영입");
        assertThat(stored(second).getStory()).isEqualTo("다저스 토로 영입");
    }

    @Test
    @DisplayName("두 선수에게 걸린 같은 기사는 한 줄로 묻고 둘 다에 같은 이름을 붙인다")
    void theSameArticleOfTwoPlayersIsAskedOnce() {
        // given
        NewsArticle lee = tagged("이정후", "키움 \"검토 안 해\"", NOW);
        NewsArticle kim = tagged("김하성", "키움 \"검토 안 해\"", NOW);
        namer.stories.put("키움 \"검토 안 해\"", "키움 복귀설");

        // when
        tag();

        // then
        assertThat(namer.asked.getFirst()).containsExactly(
                new StoryNamer.Headline(List.of("이정후", "김하성"), "키움 \"검토 안 해\""));
        assertThat(stored(lee).getStory()).isEqualTo("키움 복귀설");
        assertThat(stored(kim).getStory()).isEqualTo("키움 복귀설");
    }

    @Test
    @DisplayName("영어 기사는 한국어 제목으로 묻는다")
    void englishArticlesAreAskedByTheirKoreanTitle() {
        // given
        NewsArticle english = tagged("김혜성", "Dodgers sign Toro", NOW);
        english.enriched(null, "다저스, 토로와 계약", "요약", "fake/v1", NOW);
        articles.save(english);

        // when
        tag();

        // then
        assertThat(namer.titles(0)).containsExactly("다저스, 토로와 계약");
    }

    @Test
    @DisplayName("지시문 버전이 바뀌면 옛 이름을 이어 쓰지 않고 다시 붙인다")
    void aNewVersionNamesEverythingAgain() {
        // given
        NewsArticle article = tagged("김혜성", "다저스, 토로 영입", NOW);
        namer.stories.put("다저스, 토로 영입", "다저스 보강");
        tag();
        namer.version = "fake/s2";
        namer.stories.put("다저스, 토로 영입", "다저스 토로 영입");

        // when
        int done = tag();

        // then
        assertThat(done).isEqualTo(1);
        assertThat(namer.known.get(1)).isEmpty();
        assertThat(stored(article).getStory()).isEqualTo("다저스 토로 영입");
        assertThat(stored(article).getStoryModel()).isEqualTo("fake/s2");
    }

    @Test
    @DisplayName("AI가 답하지 못하면 거기서 멈추고 앞에 붙인 이름은 남기며, 다음 차례에 이어서 붙인다")
    void aFailureStopsTheRunAndTheNextRunContinues() {
        // given
        for (int i = 0; i < 81; i++) {
            tagged("김혜성", "기사 " + i, NOW.minusSeconds(6000 - i));
        }
        namer.answersBeforeFailure = 1;

        // when
        int first = tag();
        namer.answersBeforeFailure = Integer.MAX_VALUE;
        int second = tag();

        // then
        assertThat(first).isEqualTo(40);
        assertThat(second).isEqualTo(41);
        assertThat(articles.findAll()).allSatisfy(a -> assertThat(a.getStoryAttempts()).isZero());
    }

    @Test
    @DisplayName("답에 줄이 없는 기사는 세 번까지만 묻고, 지시문 버전이 바뀌면 다시 묻는다")
    void aMissingLineIsRetriedThreeTimes() {
        // given
        tagged("김혜성", "줄이 빠지는 기사", NOW);
        namer.missing.add("줄이 빠지는 기사");

        // when
        for (int i = 0; i < 4; i++) {
            tag();
        }

        // then
        assertThat(namer.asked).hasSize(3);

        // when
        namer.version = "fake/s2";
        tag();

        // then
        assertThat(namer.asked).hasSize(4);
    }

    @Test
    @DisplayName("답을 통째로 읽지 못하면 반씩 나눠 물어, 탓인 기사 하나만 실패로 세고 나머지 39건은 이름을 받는다")
    void anUnreadableAnswerIsAskedAgainInHalves() {
        // given
        NewsArticle poison = tagged("김혜성", "거절되는 기사", NOW.minusSeconds(7000));
        for (int i = 0; i < 39; i++) {
            tagged("김혜성", "기사 " + i, NOW.minusSeconds(6000 - i));
            namer.stories.put("기사 " + i, "키움 복귀설");
        }
        namer.poison.add("거절되는 기사");

        // when
        int done = tag();

        // then
        assertThat(done).isEqualTo(39);
        assertThat(stored(poison).getStoryAttempts()).isEqualTo(1);
        assertThat(articles.findAll()).filteredOn(a -> "키움 복귀설".equals(a.getStory())).hasSize(39);
    }

    @Test
    @DisplayName("나눠 물어도 계속 읽지 못하면 열 번 묻고 멈추며, 한 건씩 물은 세 건만 실패로 센다")
    void stopsWhenEveryAnswerIsUnreadable() {
        // given
        for (int i = 0; i < 41; i++) {
            tagged("김혜성", "기사 " + i, NOW.minusSeconds(6000 - i));
            namer.poison.add("기사 " + i);
        }

        // when
        int done = tag();

        // then
        assertThat(done).isZero();
        assertThat(namer.asked).extracting(List::size).containsExactly(40, 20, 10, 5, 3, 2, 1, 1, 1, 2);
        assertThat(articles.findAll()).filteredOn(a -> a.getStoryAttempts() > 0).extracting(NewsArticle::getTitle)
                .containsExactlyInAnyOrder("기사 0", "기사 1", "기사 2");
    }

    @Test
    @DisplayName("지시문 버전이 바뀐 뒤 답에 줄이 없으면 옛 이름을 그대로 두되, 이미 있는 이야기로는 주지 않는다")
    void theOldNameStaysUntilTheNewVersionAnswers() {
        // given
        NewsArticle article = tagged("김혜성", "다저스, 토로 영입", NOW);
        namer.stories.put("다저스, 토로 영입", "다저스 보강");
        tag();
        namer.version = "fake/s2";
        namer.missing.add("다저스, 토로 영입");
        tagged("김혜성", "다른 기사", NOW);

        // when
        tag();
        tag();

        // then
        assertThat(stored(article).getStory()).isEqualTo("다저스 보강");
        assertThat(stored(article).getStoryAttempts()).isEqualTo(2);
        assertThat(namer.known.get(2)).isEmpty();
    }

    @Test
    @DisplayName("샘플 데이터로 돌 때는 묻지 않는다")
    void sampleModeNeverAsks() {
        // given
        tagged("김혜성", "다저스, 토로 영입", NOW);

        // when // then
        assertThat(tag(DataMode.SAMPLE, NOW)).isZero();
        assertThat(namer.asked).isEmpty();
    }

    private NewsArticle stored(NewsArticle article) {
        return articles.findById(article.getId()).orElseThrow();
    }

    /** 주인공인 기사로 판단이 끝난 기사 */
    private NewsArticle tagged(String subject, String title, Instant at) {
        NewsArticle a = article(subject, title, at);
        a.destinationsTagged("fake/m1", at, false, null);
        return articles.save(a);
    }

    private void failedTagging(String title, int times) {
        NewsArticle a = article("이정후", title, NOW.minusSeconds(60));
        for (int i = 0; i < times; i++) {
            a.destinationsFailed("fake/m1");
        }
        articles.save(a);
    }

    /** 제목이 같으면 주소도 같다(두 선수에게 걸린 같은 기사) */
    private NewsArticle article(String subject, String title, Instant at) {
        return articles.save(new NewsArticle(subject, "https://news.example.kr/" + title.hashCode(), "h" + title.hashCode(),
                title, "마이데일리", at, at));
    }
}
