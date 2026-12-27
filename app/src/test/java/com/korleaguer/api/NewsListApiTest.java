package com.korleaguer.api;

import com.korleaguer.api.article.NewsListFinder;

import com.korleaguer.domain.NewsArticle;
import com.korleaguer.domain.NewsArticleRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * GET /api/news: 뉴스 탭 한 쪽(이슈 #153). 실제 명단(roster/baseball.yml)·포스팅(posting.yml, 이번 겨울 노시환)·언론사(news/sources.yml)
 * 설정과 메모리 DB로 본다.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Transactional
class NewsListApiTest {

    private static final Instant T0 = Instant.parse("2026-11-14T12:00:00Z");
    /** 같은 글로 볼 만큼 긴 첫머리(3글자 조각이 겹친다) */
    private static final String LEAD = "샌프란시스코 자이언츠가 이번 겨울 외야진을 정리하면서 이정후의 자리와 연봉 구조에 관심이 쏠리고 있다는 현지 보도가 나왔다";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private NewsArticleRepository news;

    private final JsonMapper json = JsonMapper.builder().build();
    private int seq;

    @Test
    @DisplayName("선수 고르기에는 보이는 기사가 있는 선수만 포스팅 선수부터 나온다")
    void playersAreThoseWithArticlesPostingFirstThenRosterOrder() throws Exception {
        // given
        save("김하성", "김하성 FA 소식", "마이데일리", T0);
        save("이정후", "이정후 새 타격코치", "마이데일리", T0.minusSeconds(60));
        save("노시환", "노시환 MLB 포스팅 공시", "마이데일리", T0.minusSeconds(120));
        // 뺀 언론사·주인공 아닌 기사만 있는 선수는 고르기 목록에 없다
        save("김혜성", "김혜성 다저스 소식", "없는 언론사", T0);
        offTopic(save("배지환", "배지환이 잠깐 나온 기사", "마이데일리", T0));

        // when // then
        mockMvc.perform(get("/api/news"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.players.length()").value(3))
                .andExpect(jsonPath("$.players[0].nameKo").value("노시환"))
                .andExpect(jsonPath("$.players[0].posting").value(true))
                .andExpect(jsonPath("$.players[0].playerId").doesNotExist())
                .andExpect(jsonPath("$.players[1].nameKo").value("이정후"))
                .andExpect(jsonPath("$.players[1].posting").value(false))
                .andExpect(jsonPath("$.players[1].latestAt").value("2026-11-14T11:59:00Z"))
                .andExpect(jsonPath("$.players[2].nameKo").value("김하성"))
                .andExpect(jsonPath("$.player").doesNotExist())
                .andExpect(jsonPath("$.items.length()").value(3))
                .andExpect(jsonPath("$.items[0].title").value("김하성 FA 소식"))
                .andExpect(jsonPath("$.items[0].who[0]").value("김하성"))
                .andExpect(jsonPath("$.items[2].title").value("노시환 MLB 포스팅 공시"))
                .andExpect(jsonPath("$.next").doesNotExist());
    }

    @Test
    @DisplayName("기사에 붙은 이적 소식 종류가 목록에 나오고 없으면 비어 있다")
    void itemsCarryTheMoveKind() throws Exception {
        // given
        moveKind(save("김혜성", "김혜성 다저스 트레이드 가능성", "마이데일리", T0), NewsArticle.MoveKind.TRADE_RUMOR);
        save("김혜성", "김혜성 겨울 훈련", "마이데일리", T0.minusSeconds(60));

        // when
        JsonNode page = page("김혜성", null);

        // then
        assertThat(page.get("items").get(0).get("moveKind").asString()).isEqualTo("TRADE_RUMOR");
        JsonNode none = page.get("items").get(1).get("moveKind");
        assertThat(none == null || none.isNull()).isTrue();
    }

    @Test
    @DisplayName("대표 기사에 이적 소식 종류가 없으면 같은 선수의 사본에 붙은 종류를 쓰고 다른 선수 것은 쓰지 않는다")
    void moveKindComesFromTheSamePlayersCopyOnly() throws Exception {
        // given
        save("김하성", "김하성 디트로이트 계약", "마이데일리", T0); // 대표(가장 먼저 냄), 종류 없음
        moveKind(save("김하성", "김하성 디트로이트 계약", "스포츠조선", T0.plusSeconds(600)), NewsArticle.MoveKind.SIGNED);
        save("김혜성", "김혜성 다저스 소식", "마이데일리", T0.minusSeconds(3600)); // 대표, 종류 없음
        moveKind(save("이정후", "김혜성 다저스 소식", "마이데일리", T0.minusSeconds(3000)), NewsArticle.MoveKind.TRADE_RUMOR);

        // when
        JsonNode page = page(null, null);

        // then
        assertThat(titles(page)).containsExactly("김하성 디트로이트 계약", "김혜성 다저스 소식");
        assertThat(page.get("items").get(0).get("moveKind").asString()).isEqualTo("SIGNED");
        JsonNode other = page.get("items").get(1).get("moveKind");
        assertThat(other == null || other.isNull()).isTrue();
    }

    @Test
    @DisplayName("대표 기사를 이적 소식이 아니라고 판정했으면 사본의 종류로 바꾸지 않는다")
    void aLeadJudgedNotAMoveKeepsNoMoveKind() throws Exception {
        // given
        moveKind(save("김하성", "김하성 디트로이트 이야기", "마이데일리", T0), null); // 대표, AI가 이적 소식 아님으로 봄
        moveKind(save("김하성", "김하성 디트로이트 이야기", "스포츠조선", T0.plusSeconds(600)), NewsArticle.MoveKind.TRADE_RUMOR);

        // when
        JsonNode page = page("김하성", null);

        // then
        assertThat(titles(page)).containsExactly("김하성 디트로이트 이야기");
        JsonNode kind = page.get("items").get(0).get("moveKind");
        assertThat(kind == null || kind.isNull()).isTrue();
    }

    @Test
    @DisplayName("선수를 고르면 그 선수 기사만 나온다")
    void onePlayerKeepsOnlyThatPlayersArticles() throws Exception {
        // given
        save("김하성", "김하성 FA 소식", "마이데일리", T0);
        save("이정후", "이정후 새 타격코치", "마이데일리", T0.minusSeconds(60));

        // when // then
        mockMvc.perform(get("/api/news").param("player", "이정후"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.player").value("이정후"))
                .andExpect(jsonPath("$.players.length()").value(2))
                .andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.items[0].title").value("이정후 새 타격코치"));
    }

    @Test
    @DisplayName("포스팅 선수의 국내 기사는 메이저리그 이야기만 나온다")
    void postingPlayersDomesticArticlesMustBeAboutMlb() throws Exception {
        // given
        save("노시환", "노시환 MLB 포스팅 공시", "마이데일리", T0);
        save("노시환", "한화 노시환 연봉 협상", "마이데일리", T0.minusSeconds(60)); // KBO 이야기
        save("노시환", "Roh Posted", "MLB Trade Rumors", T0.minusSeconds(120)); // 영어 매체는 그대로

        // when
        JsonNode page = page("노시환", null);

        // then
        assertThat(titles(page)).containsExactly("노시환 MLB 포스팅 공시", "Roh Posted");
    }

    @Test
    @DisplayName("선수의 최신 기사 시각은 목록에 보이는 기사로만 정한다")
    void latestAtIsTheNewestArticleThatTheListShows() throws Exception {
        // given
        save("이정후", "이정후 새 타격코치", "마이데일리", T0.minusSeconds(600));
        save("이정후", "이정후 연봉 이야기", "마이데일리", T0);
        offTopic(save("이정후", "이정후가 잠깐 나온 기사", "마이데일리", T0.plusSeconds(600))); // 주인공 아님: 세지 않는다
        save("이정후", "이정후 다른 소식", "없는 언론사", T0.plusSeconds(1200)); // 뺀 언론사: 세지 않는다
        save("노시환", "한화 노시환 연봉 협상", "마이데일리", T0.plusSeconds(600)); // 포스팅 선수의 KBO 기사: 세지 않는다
        save("노시환", "노시환 MLB 포스팅 공시", "마이데일리", T0.minusSeconds(60));

        // when // then
        mockMvc.perform(get("/api/news"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.players[0].nameKo").value("노시환"))
                .andExpect(jsonPath("$.players[0].latestAt").value("2026-11-14T11:59:00Z"))
                .andExpect(jsonPath("$.players[1].nameKo").value("이정후"))
                .andExpect(jsonPath("$.players[1].latestAt").value("2026-11-14T12:00:00Z"));
    }

    @Test
    @DisplayName("두 선수에게 같이 실린 기사는 두 이름을 단 한 줄로 나온다")
    void theSameArticleUnderTwoPlayersIsOneRowWithBothNames() throws Exception {
        // given
        save("김혜성", "다저스 김혜성·김하성 맞대결", "마이데일리", T0);
        save("김하성", "다저스 김혜성·김하성 맞대결", "마이데일리", T0);
        save("김하성", "김하성 FA 소식", "스포츠조선", T0.minusSeconds(3600));

        // when
        JsonNode page = page(null, null);

        // then
        assertThat(titles(page)).containsExactly("다저스 김혜성·김하성 맞대결", "김하성 FA 소식");
        JsonNode who = page.get("items").get(0).get("who");
        assertThat(List.of(who.get(0).asString(), who.get(1).asString())).containsExactlyInAnyOrder("김혜성", "김하성");
    }

    @Test
    @DisplayName("끝까지 넘겨 보면 같은 글은 한 줄로 묶이고 기사마다 한 번만 나온다")
    void pagingThroughEverythingShowsEachArticleOnce() throws Exception {
        // given
        // 이정후 기사 130건(10분 간격). 여러 건은 다른 언론사가 3분 먼저 같은 제목으로 냈다(한 줄로 묶이고 그 언론사가 대표).
        // 기사는 모두 170건 남짓이라 한 번에 읽는 수(BATCH 100)와 한 쪽 줄 수(PAGE 20)의 경계 여러 곳에 같은 기사 쌍이 걸친다.
        // 그래도 묶음이 두 쪽에 나뉘어 보이거나 빠지지 않아야 한다
        Set<String> expected = new HashSet<>();
        int copies = 0;
        for (int i = 0; i < 130; i++) {
            Instant at = T0.minus(Duration.ofMinutes(10L * i));
            String title = "이정후 소식 " + i;
            save("이정후", title, "마이데일리", at);
            if (i % 4 == 0 || (i >= 15 && i <= 25) || (i >= 35 && i <= 45) || (i >= 75 && i <= 85)) {
                save("이정후", title, "스포츠조선", at.minus(Duration.ofMinutes(3)));
                copies++;
            }
            expected.add(title);
        }

        List<String> seen = new ArrayList<>();
        Set<Long> ids = new HashSet<>();
        int withCopies = 0;
        String before = null;
        int pages = 0;

        // when // then
        do {
            JsonNode page = page("이정후", before);
            assertThat(page.get("items").size()).isLessThanOrEqualTo(NewsListFinder.PAGE);
            for (JsonNode item : page.get("items")) {
                seen.add(item.get("title").asString());
                assertThat(ids.add(item.get("id").asLong())).isTrue();
                if (!item.get("alsoBy").isEmpty()) {
                    withCopies++;
                }
            }
            before = page.hasNonNull("next") ? page.get("next").asString() : null;
            pages++;
        } while (before != null && pages < 20);

        assertThat(pages).isEqualTo(7); // 20줄 6쪽 + 10줄
        assertThat(seen).hasSize(130).doesNotHaveDuplicates();
        assertThat(new HashSet<>(seen)).isEqualTo(expected);
        assertThat(withCopies).isEqualTo(copies); // 같은 기사 쌍은 모두 한 줄로 묶였다
        // 늦은 순
        assertThat(seen.getFirst()).isEqualTo("이정후 소식 0");
        assertThat(seen.getLast()).isEqualTo("이정후 소식 129");
    }

    @Test
    @DisplayName("쪽이 나뉘는 시각에 걸친 같은 글 묶음은 다음 쪽에 한 줄로 나온다")
    void aCopyNewerThanTheCursorStaysWithItsGroupOnTheNextPage() throws Exception {
        // given
        // 1~20번째 줄: 10분 간격 기사 20건. 커서는 20번째 줄(190분 전)이다
        for (int i = 0; i < 20; i++) {
            save("이정후", "이정후 소식 " + i, "마이데일리", T0.minus(Duration.ofMinutes(10L * i)));
        }
        // 21번째 묶음: 원문은 커서보다 이르고(195분 전), 요약이 붙은 사본은 커서보다 늦다(185분 전, 대표 기사)
        save("이정후", "이정후 타격코치 영입", "스포츠조선", T0.minus(Duration.ofMinutes(195)));
        NewsArticle summarized = save("이정후", "이정후 타격코치 영입", "MLB Trade Rumors", T0.minus(Duration.ofMinutes(185)));
        summarized.enriched(null, "이정후 타격코치 영입", "요약", "claude-haiku-5-5", T0);
        news.save(summarized);
        // 22번째 묶음: 서로는 다른 글로 보이는 두 사본(제목도 첫머리도 다르다)을 커서보다 늦은 기사가 이어 준다
        NewsArticle o1 = save("이정후", "이정후 연봉 이야기", "마이데일리", T0.minus(Duration.ofMinutes(196)));
        NewsArticle o2 = save("이정후", "샌프란시스코 외야 정리", "스포츠조선", T0.minus(Duration.ofMinutes(198)));
        o2.fillIfEmpty(LEAD, null);
        news.save(o2);
        NewsArticle bridge = save("이정후", "이정후 연봉 이야기", "매일경제", T0.minus(Duration.ofMinutes(186)));
        bridge.fillIfEmpty(LEAD, null);
        news.save(bridge);
        assertThat(o1.getId()).isNotNull();

        // when
        JsonNode first = page("이정후", null);

        // then
        assertThat(first.get("items").size()).isEqualTo(20);

        // when
        JsonNode second = page("이정후", first.get("next").asString());

        // then
        assertThat(titles(second)).containsExactly("이정후 타격코치 영입", "샌프란시스코 외야 정리");
        JsonNode coach = second.get("items").get(0);
        assertThat(coach.get("publisher").asString()).isEqualTo("MLB Trade Rumors"); // 요약이 붙은 사본이 대표
        assertThat(coach.get("alsoBy").get(0).asString()).isEqualTo("스포츠조선");
        JsonNode chained = second.get("items").get(1);
        assertThat(chained.get("alsoBy")).hasSize(2); // 이어 주는 기사가 빠지면 두 줄로 나뉜다
        assertThat(second.hasNonNull("next")).isFalse();
    }

    @Test
    @DisplayName("메이저리그 기사가 없는 포스팅 선수는 고르기 목록에 없다")
    void postingPlayerWithOnlyDomesticKboArticlesIsNotAChoice() throws Exception {
        // given
        save("노시환", "한화 노시환 연봉 협상", "마이데일리", T0); // MLB 이야기가 아니다
        save("이정후", "이정후 새 타격코치", "마이데일리", T0);

        // when // then
        mockMvc.perform(get("/api/news"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.players.length()").value(1))
                .andExpect(jsonPath("$.players[0].nameKo").value("이정후"));
    }

    @Test
    @DisplayName("검색은 제목과 한국어 제목만 보고 요약은 보지 않는다")
    void searchLooksAtTitleAndKoreanTitleOnly() throws Exception {
        // given
        save("이정후", "이정후 새 타격코치", "마이데일리", T0);
        save("이정후", "이정후 계약 소식", "마이데일리", T0.minusSeconds(60));
        NewsArticle english = save("이정후", "Lee extension talk", "MLB Trade Rumors", T0.minusSeconds(120));
        english.enriched(null, "이정후 계약 연장 논의", "자이언츠가 이정후와 이야기했다.", "claude-haiku-5-5", T0);
        news.save(english);
        NewsArticle bySummary = save("이정후", "이정후 겨울 훈련", "마이데일리", T0.minusSeconds(180));
        bySummary.enriched(null, null, "샌프란시스코와 맺은 계약 2년째를 앞두고 훈련한다.", "claude-haiku-5-5", T0);
        news.save(bySummary);
        save("김하성", "김하성 FA 계약 임박", "마이데일리", T0.minusSeconds(240));

        // when
        // 요약에만 있는 기사(이정후 겨울 훈련)는 나오지 않는다: 목록에 제목만 보여 왜 나왔는지 알 수 없다(이슈 #161)
        JsonNode all = page(null, null, "계약");

        // then
        assertThat(titles(all)).containsExactly("이정후 계약 소식", "Lee extension talk", "김하성 FA 계약 임박");
        assertThat(all.get("query").asString()).isEqualTo("계약");

        // when // then
        // 선수 거르기와 함께
        assertThat(titles(page("이정후", null, " 계약 "))).containsExactly("이정후 계약 소식", "Lee extension talk");
        // 영어도 대소문자 상관없이
        assertThat(titles(page(null, null, "EXTENSION"))).containsExactly("Lee extension talk");
    }

    @Test
    @DisplayName("검색어의 %와 _는 글자 그대로 찾는다")
    void searchTreatsWildcardsAsLetters() throws Exception {
        // given
        save("이정후", "이정후 출루율 30% 돌파", "마이데일리", T0);
        save("이정후", "이정후 새 타격코치", "마이데일리", T0.minusSeconds(60));

        // when // then
        assertThat(titles(page(null, null, "%"))).containsExactly("이정후 출루율 30% 돌파");
        assertThat(titles(page(null, null, "_"))).isEmpty();
    }

    @Test
    @DisplayName("검색 결과를 다음 쪽까지 넘겨도 같은 기사가 되풀이되지 않는다")
    void searchPagesThroughWithoutRepeats() throws Exception {
        // given
        for (int i = 0; i < 25; i++) {
            save("이정후", "이정후 FA 소식 " + i, "마이데일리", T0.minus(Duration.ofMinutes(10L * i)));
            save("이정후", "이정후 다른 소식 " + i, "마이데일리", T0.minus(Duration.ofMinutes(10L * i + 5)));
        }

        // when
        JsonNode first = page(null, null, "fa");

        // then
        assertThat(first.get("items").size()).isEqualTo(NewsListFinder.PAGE);

        // when
        JsonNode second = page(null, first.get("next").asString(), "fa");

        // then
        List<String> seen = new ArrayList<>(titles(first));
        seen.addAll(titles(second));
        assertThat(seen).hasSize(25).doesNotHaveDuplicates().allMatch(t -> t.contains("FA"));
        assertThat(second.hasNonNull("next")).isFalse();
    }

    @Test
    @DisplayName("영어 검색어는 낱말이 통째로 같아야, 한글 검색어는 일부만 있어도 찾는다")
    void latinWordsMatchWholeWordsOnly() throws Exception {
        // given
        save("김하성", "김하성 FA 시장 1위", "마이데일리", T0);
        save("김혜성", "다저스, 김혜성 DFA 처리할 수도", "마이데일리", T0.minusSeconds(60)); // DFA(양도지명)는 FA가 아니다
        save("이정후", "Fans love Lee", "MLB Trade Rumors", T0.minusSeconds(120)); // fans 속 fa도 아니다
        for (int i = 0; i < 2; i++) {
            save("김하성", "김하성 FA 소식 " + i, "마이데일리", T0.minusSeconds(180 + 60L * i));
        }

        // when
        JsonNode found = page(null, null, "FA");

        // then
        assertThat(titles(found)).containsExactly("김하성 FA 시장 1위", "김하성 FA 소식 0", "김하성 FA 소식 1");
        // 줄 수는 목록과 따로 세므로(matching) 여기서도 DFA·fans를 빼는지 본다
        assertThat(queryCount(found)).isEqualTo(3);

        // when // then
        // 한글 말은 글자 포함 그대로
        assertThat(titles(page(null, null, "처리"))).containsExactly("다저스, 김혜성 DFA 처리할 수도");
    }

    @Test
    @DisplayName("검색 결과 수는 끝까지 넘긴 줄 수와 같고 첫 쪽에만 나온다")
    void queryCountIsTheNumberOfSearchRowsOnTheFirstPageOnly() throws Exception {
        // given
        // FA 기사 25건(앞 2건은 다른 언론사도 같은 제목으로 실어 사본이 있다: 줄은 그대로 25), 다른 기사 25건
        for (int i = 0; i < 25; i++) {
            save("이정후", "이정후 FA 소식 " + i, "마이데일리", T0.minus(Duration.ofMinutes(10L * i)));
            save("이정후", "이정후 다른 소식 " + i, "마이데일리", T0.minus(Duration.ofMinutes(10L * i + 5)));
        }
        save("이정후", "이정후 FA 소식 0", "스포츠조선", T0.plusSeconds(60));
        save("이정후", "이정후 FA 소식 1", "스포츠조선", T0.minus(Duration.ofMinutes(9)));

        // when
        JsonNode first = page(null, null, "FA");

        // then
        assertThat(first.get("items").size()).isEqualTo(NewsListFinder.PAGE);
        assertThat(queryCount(first)).isEqualTo(25);

        // when
        JsonNode second = page(null, first.get("next").asString(), "FA");

        // then
        // 끝까지 넘겨 본 줄 수와 같다
        assertThat(titles(first).size() + titles(second).size()).isEqualTo(25);
        assertThat(second.hasNonNull("next")).isFalse();
        // 둘째 쪽에는 없다(웹은 첫 쪽 값을 그대로 둔다)
        assertThat(second.has("queryCount")).isTrue();
        assertThat(queryCount(second)).isNull();

        // when // then
        // 검색어가 없으면 없다
        assertThat(queryCount(page(null, null, null))).isNull();
        assertThat(queryCount(page(null, null, "  "))).isNull();
    }

    @Test
    @DisplayName("선수를 고르면 검색 결과 수는 그 선수 기사만 센다")
    void queryCountInAPlayerScopeCountsThatPlayersRows() throws Exception {
        // given
        for (int i = 0; i < 4; i++) {
            save("김하성", "김하성 FA 시장 " + i, "마이데일리", T0.minusSeconds(60L * i));
        }
        save("김하성", "김하성 FA 시장 0", "스포츠조선", T0.plusSeconds(30)); // 같은 기사: 한 줄
        save("김하성", "김하성 겨울 훈련", "마이데일리", T0.minusSeconds(300)); // 검색어 없음
        for (int i = 0; i < 3; i++) {
            save("이정후", "이정후 FA 이야기 " + i, "마이데일리", T0.minusSeconds(600 + 60L * i));
        }

        // when
        // 선수를 고르면 그 선수 기사만 센다
        JsonNode kim = page("김하성", null, "FA");

        // then
        assertThat(titles(kim)).hasSize(4);
        assertThat(queryCount(kim)).isEqualTo(4);

        // when
        // 전체 보기는 두 선수 기사 모두
        JsonNode all = page(null, null, "FA");

        // then
        assertThat(titles(all)).hasSize(7);
        assertThat(queryCount(all)).isEqualTo(7);

        // when // then
        // 대소문자는 가리지 않는다(검색과 같다)
        assertThat(queryCount(page(null, null, "fa"))).isEqualTo(7);
        assertThat(queryCount(page("김하성", null, "훈련"))).isEqualTo(1);
    }

    @Test
    @DisplayName("31자 검색어로 물으면 HTTP 400을 준다")
    void tooLongQueryIsBadRequest() throws Exception {
        // when // then
        mockMvc.perform(get("/api/news").param("q", "가".repeat(31)))
                .andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("같은 글을 실은 다른 언론사가 한 줄에 함께 나온다")
    void copiesShowOtherPublishers() throws Exception {
        // given
        save("이정후", "이정후 새 타격코치", "마이데일리", T0);
        save("이정후", "이정후 새 타격코치", "스포츠조선", T0.plusSeconds(600));

        // when
        JsonNode item = page("이정후", null).get("items").get(0);

        // then
        assertThat(item.get("publisher").asString()).isEqualTo("마이데일리");
        assertThat(item.get("alsoBy").get(0).asString()).isEqualTo("스포츠조선");
    }

    @Test
    @DisplayName("없는 선수를 고르면 기사 없는 빈 쪽을 준다")
    void unknownPlayerIsAnEmptyPage() throws Exception {
        // given
        save("이정후", "이정후 새 타격코치", "마이데일리", T0);

        // when // then
        mockMvc.perform(get("/api/news").param("player", "없는선수"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.player").doesNotExist())
                .andExpect(jsonPath("$.players.length()").value(1))
                .andExpect(jsonPath("$.items.length()").value(0))
                .andExpect(jsonPath("$.next").doesNotExist());
    }

    @Test
    @DisplayName("형식이 잘못된 다음 쪽 커서로 물으면 HTTP 400을 준다")
    void malformedCursorIsBadRequest() throws Exception {
        // when // then
        mockMvc.perform(get("/api/news").param("before", "어제"))
                .andExpect(status().isBadRequest());
        mockMvc.perform(get("/api/news").param("before", "2026-11-14T12:00:00Z_abc"))
                .andExpect(status().isBadRequest());
    }

    private JsonNode page(String player, String before) throws Exception {
        return page(player, before, null);
    }

    private JsonNode page(String player, String before, String q) throws Exception {
        var request = get("/api/news");
        if (q != null) {
            request = request.param("q", q);
        }
        if (player != null) {
            request = request.param("player", player);
        }
        if (before != null) {
            request = request.param("before", before);
        }
        String body = mockMvc.perform(request).andExpect(status().isOk()).andReturn().getResponse()
                .getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
        return json.readTree(body);
    }

    private static List<String> titles(JsonNode page) {
        List<String> out = new ArrayList<>();
        page.get("items").forEach(item -> out.add(item.get("title").asString()));
        return out;
    }

    /** 검색 줄 수(queryCount). null이면 null */
    private static Integer queryCount(JsonNode page) {
        JsonNode count = page.get("queryCount");
        return count == null || count.isNull() ? null : count.asInt();
    }

    private NewsArticle save(String subject, String title, String publisher, Instant publishedAt) {
        int n = ++seq;
        return news.save(new NewsArticle(subject, "https://news.example/" + n, "h" + n, title, publisher, publishedAt,
                publishedAt.plusSeconds(60)));
    }

    private void moveKind(NewsArticle article, NewsArticle.MoveKind kind) {
        article.destinationsTagged("claude-haiku-5-5/v1", T0, false, kind);
        news.save(article);
    }

    private void offTopic(NewsArticle article) {
        article.destinationsTagged("claude-haiku-5-5/v1", T0, true, null);
        news.save(article);
    }
}
