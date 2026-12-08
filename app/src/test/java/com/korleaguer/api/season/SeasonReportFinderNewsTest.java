package com.korleaguer.api.season;

import com.korleaguer.api.article.PostingSummary;
import com.korleaguer.api.player.RosterMember;
import com.korleaguer.domain.NewsArticle;
import com.korleaguer.domain.NewsArticleRepository;
import com.korleaguer.domain.NewsDestination;
import com.korleaguer.domain.NewsDestinationRepository;
import com.korleaguer.domain.Player;
import com.korleaguer.domain.Team;
import com.korleaguer.support.CommittedDbTest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.time.Duration;
import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

/**
 * 성적표 '이번 겨울' 기사와 선수 화면 기사: 시즌이 끝난 뒤 기사만, 지금 수집하는 언론사만, 같은 기사는 한 줄.
 * FA 선수의 거론 구단: 거론이 많은 순, 직전 구단은 빠진다. 기사 내용은 지어낸 값이다.
 * <p>
 * 기사를 실제 DB에 저장하고 운영 빈(SeasonReportFinder)으로 고른다. 리포지토리를 가짜로 두면 어떤 조건으로 읽어도 기사를 다
 * 돌려줘서, 읽는 기사 수를 줄여도 테스트가 통과했다(이슈 #398). 지금 수집하는 언론사는 news/sources.yml 그대로다
 * (마이데일리·스포츠조선 등은 있고 '수집 안 하는 언론사'는 없다). 여기 쓴 언론사를 그 설정에서 빼면 이 테스트의 기대값도
 * 고친다.
 * <p>
 * 읽기만 하지만 되돌리는 테스트 트랜잭션(@Transactional)은 쓰지 않는다. 운영 코드가 기사를 새 트랜잭션(OptionalReads)에서
 * 따로 읽어, 커밋하지 않은 준비 데이터를 보지 못한다. 그래서 커밋하는 DB(CommittedDbTest)에 넣고 쓰는 표를 먼저 비운다.
 */
@CommittedDbTest
class SeasonReportFinderNewsTest {

    private static final Instant NOW = Instant.parse("2026-11-13T03:00:00Z");
    /** 2026 정규시즌 마지막 날(9/27, 미국 동부) 다음 날 0시 */
    private static final Instant WINTER_START = Instant.parse("2026-09-28T04:00:00Z");
    private static final String NOT_COLLECTED = "수집 안 하는 언론사";

    @Autowired
    private SeasonReportFinder finder;

    @Autowired
    private NewsArticleRepository articles;

    @Autowired
    private NewsDestinationRepository destinations;

    @BeforeEach
    void clear() {
        destinations.deleteAllInBatch();
        articles.deleteAllInBatch();
    }

    @Test
    @DisplayName("이번 겨울 기사는 시즌 뒤에 난 수집 중인 언론사 것만, 같은 기사는 한 줄이다")
    void onlyWinterArticlesFromCurrentPublishersOneLinePerStory() {
        // given
        article("https://a.example/2", "김하성 필라델피아행?", "마이데일리", "2026-11-11T00:00:00Z");
        article("https://b.example/2", "김하성 필라델피아행?", "스포츠조선", "2026-11-11T01:00:00Z");
        article("https://c.example/1", "김하성 FA 소식", NOT_COLLECTED, "2026-11-10T00:00:00Z");
        article("https://a.example/1", "김하성 시즌 마지막 경기", "마이데일리", "2026-09-27T20:00:00Z");

        // when
        List<PostingSummary.Headline> headlines = finder.winterNews("김하성", WINTER_START);

        // then
        assertThat(headlines).extracting(PostingSummary.Headline::url).containsExactly("https://a.example/2");
        assertThat(headlines.getFirst().alsoBy()).containsExactly("스포츠조선");
    }

    @Test
    @DisplayName("같은 기사와 수집 안 하는 언론사 기사가 붙이는 수보다 많아도 그 뒤의 이번 겨울 기사를 빠뜨리지 않는다")
    void winterNewsReadsPastCopiesAndHiddenArticlesBeforeTheNextStory() {
        // given
        // 'FA 선언' 한 소식을 수집하는 언론사 여섯 곳이 실었다(화면에는 한 줄)
        List<String> copiedBy = List.of("마이데일리", "스포츠조선", "연합뉴스", "뉴시스", "스포츠동아", "조선일보");
        Instant faDay = Instant.parse("2026-11-12T00:00:00Z");
        for (int i = 0; i < copiedBy.size(); i++) {
            article("https://fa.example/" + i, "김하성 FA 선언", copiedBy.get(i), faDay.plus(Duration.ofMinutes(10L * i)));
        }
        // 수집 안 하는 언론사 기사 일곱 건(화면에 보이지 않는다)
        Instant hiddenDay = Instant.parse("2026-11-11T12:00:00Z");
        for (int i = 0; i < 7; i++) {
            article("https://hidden.example/" + i, "김하성 소식 " + i, NOT_COLLECTED, hiddenDay.plus(Duration.ofHours(i)));
        }
        // 그보다 먼저 난 다른 소식 하나와 시즌 중 기사 하나. 이 소식보다 늦은 기사가 13건으로 화면에 붙이는 12건보다 많지만,
        // 그 13건은 화면에 한 줄뿐이라 이 소식도 보여야 한다
        article("https://phi.example/1", "김하성 필라델피아행?", "마이데일리", "2026-11-11T00:00:00Z");
        article("https://season.example/1", "김하성 시즌 마지막 경기", "마이데일리", "2026-09-27T20:00:00Z");

        // when
        List<PostingSummary.Headline> headlines = finder.winterNews("김하성", WINTER_START);

        // then
        assertThat(headlines).extracting(PostingSummary.Headline::url)
                .containsExactly("https://fa.example/0", "https://phi.example/1");
        assertThat(headlines.getFirst().alsoBy()).containsExactly("스포츠조선", "연합뉴스", "뉴시스", "스포츠동아", "조선일보");
    }

    @Test
    @DisplayName("선수 페이지는 시즌 중 기사도 넣고 수집을 그만둔 언론사는 빼며 정한 개수만 준다")
    void playerPageNewsUsesTheSameRulesWithoutTheWinterCutAndAtMostLimit() {
        // given
        article("https://a.example/3", "김하성 FA 선언", "마이데일리", "2026-11-12T00:00:00Z");
        article("https://a.example/2", "김하성 필라델피아행?", "마이데일리", "2026-11-11T00:00:00Z");
        article("https://c.example/1", "김하성 FA 소식", NOT_COLLECTED, "2026-11-10T00:00:00Z");
        article("https://a.example/1", "김하성 시즌 마지막 경기", "마이데일리", "2026-09-27T20:00:00Z");

        // when // then
        assertThat(finder.news("김하성", Instant.EPOCH, 10)).extracting(PostingSummary.Headline::url)
                .containsExactly("https://a.example/3", "https://a.example/2", "https://a.example/1");
        assertThat(finder.news("김하성", Instant.EPOCH, 2)).hasSize(2);
    }

    @Test
    @DisplayName("최근 기사에 관계없는 기사가 몰려 있어도 그보다 앞서 난 보일 기사로 정한 개수를 채운다")
    void playerPageNewsFillsTheLimitPastManyRecentOffTopicArticles() {
        // given
        // 이슈 #424: 2026-12 이정후는 최근 40건 중 36건이 '주인공 아님'이라 선수 화면에 10건 중 4건만 나왔다
        Instant offTopicDay = Instant.parse("2026-11-12T00:00:00Z");
        for (int i = 0; i < 45; i++) {
            NewsArticle offTopic = article("https://off.example/" + i, "다른 선수 소식 " + i, "마이데일리",
                    offTopicDay.plus(Duration.ofMinutes(10L * i)));
            offTopic.destinationsTagged("v1", NOW, true, null);
            articles.save(offTopic);
        }
        Instant olderDay = Instant.parse("2026-11-01T00:00:00Z");
        for (int i = 0; i < 3; i++) {
            article("https://shown.example/" + i, "김하성 소식 " + i, "마이데일리", olderDay.plus(Duration.ofDays(i)));
        }

        // when
        List<PostingSummary.Headline> headlines = finder.news("김하성", Instant.EPOCH, 2);

        // then
        assertThat(headlines).extracting(PostingSummary.Headline::url)
                .containsExactly("https://shown.example/2", "https://shown.example/1");
    }

    @Test
    @DisplayName("선수 이름이 없으면 이번 겨울 기사가 없다")
    void noNameMeansNoArticles() {
        // given
        article("https://a.example/2", "김하성 필라델피아행?", "마이데일리", "2026-11-11T00:00:00Z");

        // when // then
        assertThat(finder.winterNews(null, Instant.EPOCH)).isEmpty();
    }

    @Test
    @DisplayName("FA 선수의 거론 구단은 거론이 많은 순으로 나오고 직전 구단은 빠진다")
    void aFreeAgentGetsTheTeamsLinkedToHimButNotHisLastTeam() {
        // given
        // 이슈 #140: 김하성(FA, 직전 애틀랜타)의 기사에서 AI가 고른 구단. 애틀랜타는 세지 않는다
        tagged(article("https://a.example/phi1", "김하성, 필라델피아와 협상", "마이데일리", "2026-11-12T01:00:00Z"),
                "PHI", NewsDestination.Stance.LINKED);
        tagged(article("https://b.example/phi2", "필라델피아, 김하성 영입 검토", "스포츠조선", "2026-11-11T01:00:00Z"),
                "PHI", NewsDestination.Stance.LINKED);
        tagged(article("https://a.example/sea", "시애틀도 김하성 주목", "마이데일리", "2026-11-12T02:00:00Z"),
                "SEA", NewsDestination.Stance.LINKED);
        tagged(article("https://a.example/atl", "애틀랜타, 김하성 잡을까", "마이데일리", "2026-11-10T01:00:00Z"),
                "ATL", NewsDestination.Stance.DOUBTED);
        // 세는 기간(한국 날짜로 오늘까지 7일)의 첫 순간(한국 11-07 0시)에 난 기사는 센다
        tagged(article("https://b.example/phi3", "김하성 필라델피아 후보", "스포츠조선", "2026-11-06T15:00:00Z"),
                "PHI", NewsDestination.Stance.LINKED);
        // 세지 않는 기사: 수집 안 하는 언론사 기사, 세는 기간 바로 전(한국 11-06 23:59)에 난 기사
        tagged(article("https://c.example/sea", "김하성 시애틀 유력", NOT_COLLECTED, "2026-11-12T03:00:00Z"),
                "SEA", NewsDestination.Stance.LINKED);
        tagged(article("https://a.example/old", "김하성 시애틀과 만남", "마이데일리", "2026-11-06T14:59:00Z"),
                "SEA", NewsDestination.Stance.LINKED);

        // when
        PostingSummary.LinkedTeams linked = finder.freeAgentLinkedTeams(member("김하성", "ATL", true), NOW);

        // then
        assertThat(linked.teams()).extracting(PostingSummary.LinkedTeam::abbreviation, PostingSummary.LinkedTeam::linked)
                .containsExactly(tuple("PHI", 3), tuple("SEA", 1));
    }

    @Test
    @DisplayName("소속팀이 있거나 반대 전망 기사뿐이면 거론 구단을 보이지 않는다")
    void noLinkedTeamsForAPlayerWithATeamOrWithoutAnyLinkedMention() {
        // given
        tagged(article("이정후", "https://a.example/lee", "양키스, 이정후 관심", "마이데일리",
                        Instant.parse("2026-11-10T01:00:00Z")),
                "NYY", NewsDestination.Stance.LINKED);
        tagged(article("https://a.example/kim", "양키스는 김하성 영입 안 할 듯", "마이데일리", "2026-11-10T01:00:00Z"),
                "NYY", NewsDestination.Stance.DOUBTED);

        // when // then
        assertThat(finder.freeAgentLinkedTeams(member("이정후", "SF", false), NOW)).isNull();
        // 반대 전망뿐이면 보일 것이 없다
        assertThat(finder.freeAgentLinkedTeams(member("김하성", "ATL", true), NOW)).isNull();
    }

    private static RosterMember member(String name, String lastTeam, boolean ended) {
        Team team = new Team(1L);
        team.update(lastTeam, lastTeam);
        return new RosterMember(new Player(name), team, ended);
    }

    /** 김하성 기사 */
    private NewsArticle article(String url, String title, String publisher, String publishedAt) {
        return article("김하성", url, title, publisher, Instant.parse(publishedAt));
    }

    private NewsArticle article(String url, String title, String publisher, Instant publishedAt) {
        return article("김하성", url, title, publisher, publishedAt);
    }

    private NewsArticle article(String subject, String url, String title, String publisher, Instant publishedAt) {
        return articles.save(new NewsArticle(subject, url, url, title, publisher, publishedAt, publishedAt));
    }

    private void tagged(NewsArticle article, String team, NewsDestination.Stance stance) {
        destinations.save(new NewsDestination(article.getId(), team, stance));
    }
}
