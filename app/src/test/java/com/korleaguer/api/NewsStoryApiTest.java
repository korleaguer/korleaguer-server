package com.korleaguer.api;

import com.korleaguer.domain.NewsArticle;
import com.korleaguer.domain.NewsArticleRepository;
import org.junit.jupiter.api.BeforeEach;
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

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * GET /api/news의 이야기 목록(stories)과 이야기로 거르기(story, 이슈 #618). 실제 명단·언론사 설정과 메모리 DB로 본다.
 * 앱 시계는 실제 시계라 기사 시각은 지금을 기준으로 만든다.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Transactional
class NewsStoryApiTest {

    private static final String RETURN = "키움 복귀설";
    private static final String TORO = "다저스 토로 영입";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private NewsArticleRepository news;

    private final JsonMapper json = JsonMapper.builder().build();
    private int seq;
    private Instant now;

    @BeforeEach
    void setUp() {
        now = Instant.now().truncatedTo(ChronoUnit.SECONDS);
    }

    @Test
    @DisplayName("이야기를 고르면 그 이름이 붙은 기사만 나오고 줄 수도 그 이야기만 센다")
    void filtersByStory() throws Exception {
        // given
        save("이정후", "이정후 키움 온다?", RETURN, now.minusSeconds(60));
        save("김하성", "김하성 국내 복귀는", RETURN, now.minusSeconds(120));
        save("김혜성", "키움 \"검토 안 해\"", RETURN, now.minusSeconds(180));
        save("김혜성", "다저스, 토로 영입", TORO, now.minusSeconds(240));
        save("김혜성", "김혜성 키움 시절 이야기", null, now.minusSeconds(300));

        // when
        JsonNode page = page("story", " " + RETURN + " ");

        // then
        assertThat(titles(page)).containsExactly("이정후 키움 온다?", "김하성 국내 복귀는", "키움 \"검토 안 해\"");
        assertThat(page.get("story").asString()).isEqualTo(RETURN);
        assertThat(page.get("query").isNull()).isTrue();
        assertThat(page.get("queryCount").asInt()).isEqualTo(3);
        assertThat(stories(page)).containsExactly(RETURN + " 3");
    }

    @Test
    @DisplayName("선수를 고르면 이야기도 그 선수 기사만 세고 거른다")
    void storiesStayInsideThePlayerScope() throws Exception {
        // given
        for (int i = 0; i < 3; i++) {
            save("김혜성", "김혜성 자리 " + i, TORO, now.minusSeconds(60 + i));
            save("이정후", "이정후 키움 " + i, RETURN, now.minusSeconds(160 + i));
        }
        save("김혜성", "김혜성 키움 온다?", RETURN, now.minusSeconds(30));

        // when
        JsonNode kim = page("player", "김혜성", "story", RETURN);
        JsonNode all = page();

        // then
        assertThat(titles(kim)).containsExactly("김혜성 키움 온다?");
        assertThat(kim.get("queryCount").asInt()).isEqualTo(1);
        assertThat(stories(kim)).containsExactly(TORO + " 3");
        assertThat(stories(all)).containsExactly(RETURN + " 4", TORO + " 3");
        assertThat(all.get("story").isNull()).isTrue();
        assertThat(all.get("queryCount").isNull()).isTrue();
    }

    @Test
    @DisplayName("이야기와 검색어를 함께 주면 둘 다 맞는 기사만 나온다")
    void storyAndSearchNarrowTogether() throws Exception {
        // given
        save("김혜성", "키움 \"검토 안 해\"", RETURN, now.minusSeconds(60));
        save("이정후", "이정후 국내 복귀는", RETURN, now.minusSeconds(120));
        save("김혜성", "김혜성 키움 시절", null, now.minusSeconds(180));

        // when
        JsonNode page = page("story", RETURN, "q", "키움");

        // then
        assertThat(titles(page)).containsExactly("키움 \"검토 안 해\"");
        assertThat(page.get("queryCount").asInt()).isEqualTo(1);
    }

    @Test
    @DisplayName("이야기는 최근 7일 기사만 세지만, 고르면 그보다 오래된 기사도 나온다")
    void storiesCountSevenDaysButTheListGoesFurtherBack() throws Exception {
        // given
        save("김혜성", "첫 기사", TORO, now.minusSeconds(60));
        save("김혜성", "둘째 기사", TORO, now.minusSeconds(120));
        save("김혜성", "7일이 거의 된 기사", TORO, now.minus(Duration.ofDays(7)).plusSeconds(120));
        save("김혜성", "7일을 넘긴 기사", TORO, now.minus(Duration.ofDays(7)).minusSeconds(1));

        // when
        JsonNode page = page("story", TORO);

        // then
        assertThat(stories(page)).containsExactly(TORO + " 3");
        assertThat(titles(page)).hasSize(4).endsWith("7일을 넘긴 기사");
        assertThat(page.get("queryCount").asInt()).isEqualTo(4);
    }

    @Test
    @DisplayName("다음 쪽으로 넘겨도 그 이야기 기사만 이어지고 이야기 목록은 첫 쪽에만 나온다")
    void pagingKeepsTheStory() throws Exception {
        // given
        for (int i = 0; i < 21; i++) {
            save("김혜성", "토로 기사 " + i, TORO, now.minusSeconds(60 + 2L * i));
            save("김혜성", "다른 기사 " + i, null, now.minusSeconds(61 + 2L * i));
        }

        // when
        JsonNode first = page("story", TORO);
        JsonNode second = page("story", TORO, "before", first.get("next").asString());

        // then
        assertThat(titles(first)).hasSize(20).allMatch(t -> t.startsWith("토로 기사"));
        assertThat(titles(second)).containsExactly("토로 기사 20");
        assertThat(stories(second)).isEmpty();
        assertThat(second.get("queryCount").isNull()).isTrue();
    }

    @Test
    @DisplayName("없는 이야기를 고르면 빈 목록과 0건을 주고, 31자 이름은 400으로 답한다")
    void anUnknownStoryIsEmptyAndATooLongOneIsBadRequest() throws Exception {
        // given
        save("김혜성", "김혜성 훈련", null, now.minusSeconds(60));

        // when
        JsonNode page = page("story", "가".repeat(30));

        // then
        assertThat(titles(page)).isEmpty();
        assertThat(page.get("queryCount").asInt()).isZero();
        assertThat(stories(page)).isEmpty();
        mockMvc.perform(get("/api/news").param("story", "가".repeat(31))).andExpect(status().isBadRequest());
    }

    /** 이름과 값을 번갈아 준 파라미터로 한 쪽을 받는다 */
    private JsonNode page(String... params) throws Exception {
        var request = get("/api/news");
        for (int i = 0; i < params.length; i += 2) {
            request = request.param(params[i], params[i + 1]);
        }
        return json.readTree(mockMvc.perform(request).andExpect(status().isOk()).andReturn().getResponse()
                .getContentAsString(StandardCharsets.UTF_8));
    }

    private static List<String> titles(JsonNode page) {
        List<String> out = new ArrayList<>();
        page.get("items").forEach(item -> out.add(item.get("title").asString()));
        return out;
    }

    private static List<String> stories(JsonNode page) {
        List<String> out = new ArrayList<>();
        page.get("stories").forEach(s -> out.add(s.get("name").asString() + " " + s.get("count").asInt()));
        return out;
    }

    private void save(String subject, String title, String story, Instant at) {
        int n = ++seq;
        NewsArticle article = new NewsArticle(subject, "https://news.example/s" + n, "hs" + n, title, "마이데일리", at, at);
        article.storyNamed("fake/s1", story);
        news.save(article);
    }
}
