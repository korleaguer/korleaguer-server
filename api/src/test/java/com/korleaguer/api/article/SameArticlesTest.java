package com.korleaguer.api.article;

import com.korleaguer.domain.NewsArticle;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** 언론사만 다른 같은 기사 알아보기와 묶기(이슈 #113). 기사 글은 지어낸 것이다 */
class SameArticlesTest {

    /** 통신사 원문(맨 앞 출처·기자 표시가 붙는다) */
    private static final String WIRE = "(서울=통신사) 홍길동 기자 = 메이저리그 진출을 노리는 노시환과 뉴욕 메츠 새 타격코치의 "
            + "한화 시절 인연이 미국 현지에서 눈길을 끌고 있다. 칼럼니스트는 코치가 노시환의 성장에 큰 영향을 줬다고 소개했다.";
    /** 다른 언론사가 제목만 바꿔 그대로 실은 것 */
    private static final String COPY = "메이저리그 진출을 노리는 노시환과 뉴욕 메츠 새 타격코치의 한화 시절 인연이 미국 현지에서 "
            + "눈길을 끌고 있다. 칼럼니스트는 코치가 노시환의 성장에 큰 영향을 줬다고 소개했다.";
    /** 같은 소식을 그 언론사가 따로 쓴 것 */
    private static final String OWN = "[스포츠신문 김기자] 뉴욕 메츠가 새로 데려온 타격코치가 한화에서 노시환을 가르쳤던 인연으로 "
            + "화제다. 현지 칼럼니스트가 두 사람의 과거를 짚으며 메츠행 가능성도 언급했다.";

    @Test
    @DisplayName("따옴표 모양만 다른 제목이면 같은 기사로 본다")
    void theSameTitleWithOtherQuoteMarksIsTheSameArticle() {
        // when // then
        // 뉴시스 기사를 동아일보가 실었다: 따옴표 모양만 다르다(운영 11-11)
        assertThat(SameArticles.same(
                article(1, "'MLB 도전' 노시환, 메츠 코치와의 인연도 '눈길'", "뉴시스", "2026-11-11T02:13:00Z", null),
                article(2, "‘MLB 도전’ 노시환, 메츠 코치와의 인연도 ‘눈길’", "동아일보", "2026-11-11T02:25:00Z", null)))
                .isTrue();
    }

    @Test
    @DisplayName("제목이 달라도 본문 첫머리가 같으면 같은 기사로 본다")
    void aWireStoryRunUnderAnotherTitleIsTheSameArticle() {
        // when // then
        assertThat(SameArticles.same(article(1, "노시환과 메츠 코치의 인연, 미국 현지서 화제", "연합뉴스", "2026-11-11T00:30:00Z", WIRE),
                article(2, "'노시환 특급 인맥?' 메츠 코치와 인연", "노컷뉴스", "2026-11-11T01:23:00Z", COPY))).isTrue();
    }

    @Test
    @DisplayName("같은 소식이라도 언론사가 따로 쓴 글이면 다른 기사로 본다")
    void theSameNewsWrittenByEachOutletIsNotTheSameArticle() {
        // when // then
        assertThat(SameArticles.same(article(1, "노시환과 메츠 코치의 인연, 미국 현지서 화제", "연합뉴스", "2026-11-11T00:30:00Z", WIRE),
                article(2, "메츠 새 코치와 노시환의 인연 화제", "스포츠신문", "2026-11-11T01:00:00Z", OWN))).isFalse();
    }

    @ParameterizedTest(name = "함께 쓴 글 {0}글자(조각 {0}-2개), 한쪽에만 있는 조각 {1}개면 같은 기사: {2}")
    @CsvSource({"47, 55, false", "47, 54, true", "152, 184, false", "152, 183, true"})
    @DisplayName("첫머리 3글자 조각이 겹친 비율이 0.45를 넘어야 같은 기사로 본다")
    void leadOverlapMustBeAboveTheLimit(int sharedLetters, int own, boolean same) {
        // given
        // 글자가 모두 다른 글이라 3글자 조각 수는 글자 수 - 2다. 원문 뒤와 사본 앞(앞에 한 문장을 붙여 실은 사본)에 붙인 글자
        // 수만큼 한쪽에만 있는 조각이 생긴다. 겹친 비율 = 함께 있는 조각 ÷ (함께 있는 조각 + own): 45÷100은 꼭 0.45,
        // 45÷99는 0.4545, 150÷334는 0.4491, 150÷333은 0.4505
        String shared = distinctHangul(1000, sharedLetters);
        NewsArticle wire = article(1, "이정후 재계약 소식", "연합뉴스", "2026-11-11T00:30:00Z",
                shared + distinctHangul(2000, own / 2));
        NewsArticle copy = article(2, "이정후 새 계약", "노컷뉴스", "2026-11-11T01:00:00Z",
                distinctHangul(0, own - own / 2) + shared);

        // when // then
        assertThat(SameArticles.same(wire, copy)).isEqualTo(same);
    }

    @Test
    @DisplayName("첫머리에 같은 구절이 되풀이돼도 조각은 한 번씩만 센다")
    void repeatedPassagesInALeadCountOnce() {
        // given
        // 원문은 47글자(조각 45개)를 세 번 되풀이했다. 되풀이를 한 번씩만 세면 원문 조각 47개(이음매 2개 포함), 사본 조각
        // 85개 가운데 45개가 겹친다(45 ÷ 87 = 0.52). 되풀이를 모두 세면 0.25로 떨어져 다른 기사가 된다
        String passage = distinctHangul(0, 47);
        NewsArticle wire = article(1, "이정후 재계약 소식", "연합뉴스", "2026-11-11T00:30:00Z", passage + passage + passage);
        NewsArticle copy = article(2, "이정후 새 계약", "노컷뉴스", "2026-11-11T01:00:00Z", passage + distinctHangul(100, 40));

        // when // then
        assertThat(SameArticles.same(wire, copy)).isTrue();
    }

    @Test
    @DisplayName("첫머리가 아주 긴 같은 글도 같은 기사로 본다")
    void veryLongIdenticalLeadsAreTheSameArticle() {
        // given
        // 조각이 2천 개쯤인 같은 글. 조각을 다 견주기 전에 겹칠 수 있는 최대치를 어림하는데(이슈 #548), 조각이 많아도 그 어림이
        // 실제로 겹친 수보다 작아지지 않아야 같은 글을 놓치지 않는다
        String lead = distinctHangul(0, 2000);
        NewsArticle wire = article(1, "이정후 재계약 소식", "연합뉴스", "2026-11-11T00:30:00Z", lead);
        NewsArticle copy = article(2, "이정후 새 계약", "노컷뉴스", "2026-11-11T01:00:00Z", lead);

        // when // then
        assertThat(SameArticles.same(wire, copy)).isTrue();
    }

    @Test
    @DisplayName("이모지처럼 두 칸짜리 글자가 붙은 제목도 글자만 같으면 같은 기사로 본다")
    void titlesWithEmojiAreComparedByLettersOnly() {
        // when // then
        assertThat(SameArticles.same(
                article(1, "\uD83D\uDD25 이정후, 샌프란시스코와 재계약", "뉴시스", "2026-11-11T02:13:00Z", null),
                article(2, "이정후, 샌프란시스코와 재계약 \uD83D\uDD25", "동아일보", "2026-11-11T02:25:00Z", null)))
                .isTrue();
        assertThat(SameArticles.same(
                article(1, "\uD83D\uDD25 이정후, 샌프란시스코와 재계약", "뉴시스", "2026-11-11T02:13:00Z", null),
                article(2, "\uD83D\uDD25 이정후, 샌프란시스코와 연장 계약", "동아일보", "2026-11-11T02:25:00Z", null)))
                .isFalse();
    }

    @Test
    @DisplayName("본문 첫머리가 너무 짧으면 글이 같아도 같은 기사로 보지 않는다")
    void shortLeadsAreNotCompared() {
        // when // then
        assertThat(SameArticles.same(article(1, "노시환 포스팅", "마이데일리", "2026-11-02T00:00:00Z", "노시환이 포스팅됐다."),
                article(2, "노시환 공시", "스포츠신문", "2026-11-02T01:00:00Z", "노시환이 포스팅됐다."))).isFalse();
    }

    @Test
    @DisplayName("제목이 같아도 사흘 차이로 나온 기사는 묶지 않는다")
    void theSameTitleDaysApartIsNotTheSameArticle() {
        // given
        // 연재 제목처럼 다른 날 같은 제목으로 나온 새 기사는 옛 기사와 묶지 않는다(NEAR 이틀)
        NewsArticle earlier = article(1, "[MLB 오늘] 노시환 소식", "스포츠신문", "2026-11-02T00:00:00Z", null);
        NewsArticle later = article(2, "[MLB 오늘] 노시환 소식", "스포츠신문", "2026-11-05T00:00:00Z", null);

        // when // then
        assertThat(SameArticles.same(earlier, later)).isFalse();
        assertThat(SameArticles.group(List.of(later, earlier))).extracting(g -> g.article().getId())
                .containsExactly(2L, 1L);
    }

    @Test
    @DisplayName("묶음은 가장 먼저 난 기사를 보이고 나머지 언론사를 낸 순서로 적는다")
    void aGroupShowsTheFirstPublishedArticleAndTheOtherOutletsInOrder() {
        // given
        NewsArticle wire = summarized(article(1, "노시환과 메츠 코치의 인연", "연합뉴스", "2026-11-11T00:30:00Z", WIRE));
        NewsArticle tv = summarized(article(2, "노시환과 메츠 코치의 인연, 현지도 관심", "SBS", "2026-11-11T01:44:00Z", COPY));
        NewsArticle paper = summarized(article(3, "'노시환 특급 인맥?'", "노컷뉴스", "2026-11-11T01:23:00Z", COPY));
        NewsArticle other = summarized(article(4, "노시환 수비 호평", "마이데일리", "2026-11-11T03:00:00Z", OWN));

        // when
        List<SameArticles.Group> groups = SameArticles.group(List.of(other, tv, paper, wire)); // 늦은 순으로 온다

        // then
        assertThat(groups).extracting(g -> g.article().getId()).containsExactly(4L, 1L); // 묶음은 대표의 늦은 순
        assertThat(groups.get(1).alsoBy()).containsExactly("노컷뉴스", "SBS"); // 낸 순
        assertThat(groups.get(1).contains(2L)).isTrue();
        assertThat(groups.getFirst().alsoBy()).isEmpty();
    }

    @Test
    @DisplayName("대표가 아닌 사본을 열면 그 언론사를 빼고 대표 언론사를 넣어 적는다")
    void otherOutletsAreCountedFromTheArticleBeingShown() {
        // given
        // 기사 페이지는 대표가 아닌 사본도 연다(이슈 #180): 그 사본의 언론사는 빠지고 대표 언론사가 들어간다
        NewsArticle wire = summarized(article(1, "노시환과 메츠 코치의 인연", "연합뉴스", "2026-11-11T00:30:00Z", WIRE));
        NewsArticle paper = article(2, "'노시환 특급 인맥?'", "노컷뉴스", "2026-11-11T01:23:00Z", COPY);
        NewsArticle tv = article(3, "노시환과 메츠 코치의 인연, 현지도 관심", "SBS", "2026-11-11T01:44:00Z", COPY);
        NewsArticle paperAgain = article(4, "'노시환 특급 인맥?' 메츠 코치", "노컷뉴스", "2026-11-11T02:00:00Z", COPY);

        // when
        SameArticles.Group group = SameArticles.group(List.of(paperAgain, tv, paper, wire)).getFirst();

        // then
        assertThat(group.article()).isSameAs(wire);
        assertThat(group.alsoBy(wire)).isEqualTo(group.alsoBy()).containsExactly("노컷뉴스", "SBS"); // 목록 한 줄과 같다
        assertThat(group.alsoBy(paper)).containsExactly("연합뉴스", "SBS"); // 낸 순, 두 번 실은 노컷뉴스도 빠진다
        assertThat(group.alsoBy(tv)).containsExactly("연합뉴스", "노컷뉴스"); // 같은 언론사는 한 번
    }

    @Test
    @DisplayName("같은 기사가 없으면 다른 언론사 목록이 비어 있다")
    void anArticleWithNoCopiesHasNoOtherOutlets() {
        // given
        NewsArticle alone = article(1, "노시환 수비 호평", "마이데일리", "2026-11-11T03:00:00Z", OWN);

        // when
        SameArticles.Group group = SameArticles.group(List.of(alone)).getFirst();

        // then
        assertThat(group.alsoBy()).isEmpty();
        assertThat(group.alsoBy(alone)).isEmpty();
    }

    @Test
    @DisplayName("먼저 난 기사에 요약이 없으면 요약이 있는 사본을 대표로 보인다")
    void aSummarizedCopyLeadsWhenTheFirstOneHasNoSummary() {
        // given
        // 조선일보처럼 본문을 못 읽어 요약이 없는 사본보다 요약이 있는 기사를 보인다
        NewsArticle first = article(1, "'307억 포기' 노시환이 유격수?", "스포츠조선", "2026-11-12T00:50:00Z", null);
        NewsArticle copy = summarized(article(2, "'307억 포기' 노시환이 유격수?", "조선일보", "2026-11-12T02:00:00Z", null));

        // when
        SameArticles.Group group = SameArticles.group(List.of(copy, first)).getFirst();

        // then
        assertThat(group.article().getId()).isEqualTo(2L);
        assertThat(group.alsoBy()).containsExactly("스포츠조선");
    }

    /** 서로 다른 한글 count글자('가'에서 from번째 글자부터 차례로) */
    private static String distinctHangul(int from, int count) {
        StringBuilder text = new StringBuilder();
        for (int i = 0; i < count; i++) {
            text.append((char) ('가' + from + i));
        }
        return text.toString();
    }

    private static NewsArticle summarized(NewsArticle article) {
        article.enriched(null, null, "요약이다.", "claude-haiku-5-5/v4", article.getPublishedAt().plusSeconds(600));
        return article;
    }

    private static NewsArticle article(long id, String title, String publisher, String publishedAt, String lead) {
        NewsArticle article = new NewsArticle("노시환", "https://news.example/" + id, "h" + id, title, publisher,
                Instant.parse(publishedAt), Instant.parse(publishedAt).plusSeconds(60));
        ReflectionTestUtils.setField(article, "id", id);
        article.fillIfEmpty(lead, null);
        return article;
    }
}
