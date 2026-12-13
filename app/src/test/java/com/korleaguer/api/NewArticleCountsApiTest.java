package com.korleaguer.api;

import com.korleaguer.domain.NewsArticle;
import com.korleaguer.domain.NewsArticleRepository;
import com.korleaguer.domain.PlayerRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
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

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * GET /api/news/new-counts: 선수별 새 기사 수(이슈 #560). 실제 명단·언론사 설정과 메모리 DB로 본다.
 * 앱 시계는 실제 시계라 기사 시각은 지금을 기준으로 만든다.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Transactional
class NewArticleCountsApiTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private NewsArticleRepository news;

    @Autowired
    private PlayerRepository players;

    private final JsonMapper json = JsonMapper.builder().build();
    private int seq;
    private Instant now;
    private long leeId;
    private long kimId;

    @BeforeEach
    void setUp() {
        now = Instant.now().truncatedTo(ChronoUnit.SECONDS);
        leeId = players.findByNameKo("이정후").orElseThrow().getId();
        kimId = players.findByNameKo("김하성").orElseThrow().getId();
    }

    @Test
    @DisplayName("기준 시각 뒤에 나온 기사만 뉴스 목록과 같은 기준으로 센다")
    void countsOnlyArticlesTheNewsListShowsAfterSince() throws Exception {
        // given
        Instant since = now.minus(Duration.ofDays(2));
        save("이정후", "이정후 새 타격코치", "마이데일리", since.plus(Duration.ofHours(1)));
        save("이정후", "이정후 연봉 이야기", "마이데일리", since.plus(Duration.ofHours(5)));
        save("이정후", "이정후 연봉 이야기", "스포츠조선", since.plus(Duration.ofHours(6))); // 같은 글: 한 건
        save("이정후", "이정후 지난 소식", "마이데일리", since.minus(Duration.ofHours(1))); // 기준 전
        offTopic(save("이정후", "이정후가 잠깐 나온 기사", "마이데일리", since.plus(Duration.ofHours(2)))); // 주인공 아님
        save("이정후", "이정후 다른 소식", "없는 언론사", since.plus(Duration.ofHours(3))); // 받지 않는 언론사

        // when
        JsonNode body = counts(leeId + "," + kimId, since.toString());

        // then
        assertThat(body.get("since").asString()).isEqualTo(since.toString());
        assertThat(body.get("counts")).hasSize(2);
        assertThat(body.get("counts").get(0).get("playerId").asLong()).isEqualTo(leeId);
        assertThat(body.get("counts").get(0).get("count").asInt()).isEqualTo(2);
        assertThat(body.get("counts").get(1).get("playerId").asLong()).isEqualTo(kimId);
        assertThat(body.get("counts").get(1).get("count").asInt()).isZero();
    }

    @Test
    @DisplayName("기준 시각에 딱 나온 기사는 새 기사가 아니고 1초 뒤에 나온 기사는 새 기사다")
    void anArticleAtSinceIsOldAndOneSecondLaterIsNew() throws Exception {
        // given
        Instant since = now.minus(Duration.ofDays(1));
        save("이정후", "이정후 새 타격코치", "마이데일리", since);
        save("김하성", "김하성 FA 소식", "마이데일리", since.plusSeconds(1));

        // when
        JsonNode body = counts(leeId + "," + kimId, since.toString());

        // then
        assertThat(count(body, leeId)).isZero();
        assertThat(count(body, kimId)).isEqualTo(1);
    }

    @Test
    @DisplayName("기준 전에 나온 기사를 다른 언론사가 기준 뒤에 다시 실어도 새 기사로 세지 않는다")
    void aLateCopyOfAnOldArticleIsNotNew() throws Exception {
        // given
        Instant since = now.minus(Duration.ofDays(1));
        save("이정후", "이정후 연봉 이야기", "마이데일리", since.minus(Duration.ofHours(3)));
        save("이정후", "이정후 연봉 이야기", "스포츠조선", since.plus(Duration.ofHours(1)));

        // when
        JsonNode body = counts(String.valueOf(leeId), since.toString());

        // then
        assertThat(count(body, leeId)).isZero();
    }

    @Test
    @DisplayName("두 선수에게 같이 실린 기사는 선수마다 한 건씩 센다")
    void anArticleOnTwoPlayersCountsForBoth() throws Exception {
        // given
        Instant since = now.minus(Duration.ofDays(1));
        save("이정후", "김하성·이정후 어떡해", "마이데일리", since.plus(Duration.ofHours(1)));
        save("김하성", "김하성·이정후 어떡해", "마이데일리", since.plus(Duration.ofHours(1)));

        // when
        JsonNode body = counts(kimId + "," + leeId, since.toString());

        // then
        assertThat(body.get("counts").get(0).get("playerId").asLong()).isEqualTo(kimId);
        assertThat(count(body, kimId)).isEqualTo(1);
        assertThat(count(body, leeId)).isEqualTo(1);
    }

    @Test
    @DisplayName("30일보다 오래된 기준 시각은 30일 전으로 잘라 센다")
    void sinceOlderThanThirtyDaysIsCutToThirtyDaysAgo() throws Exception {
        // given
        Instant thirtyDaysAgo = now.minus(Duration.ofDays(30));
        save("이정후", "이정후 새 타격코치", "마이데일리", thirtyDaysAgo.plus(Duration.ofMinutes(10))); // 30일 안: 센다
        save("이정후", "이정후 지난 소식", "마이데일리", thirtyDaysAgo.minus(Duration.ofMinutes(10))); // 30일 밖: 세지 않는다

        // when
        JsonNode body = counts(String.valueOf(leeId), now.minus(Duration.ofDays(40)).toString());

        // then
        assertThat(count(body, leeId)).isEqualTo(1);
        Instant cut = Instant.parse(body.get("since").asString());
        assertThat(cut).isBetween(thirtyDaysAgo, thirtyDaysAgo.plus(Duration.ofMinutes(1)));
    }

    @Test
    @DisplayName("지금보다 늦은 기준 시각은 지금으로 잘라 센다")
    void sinceInTheFutureIsCutToNow() throws Exception {
        // given
        save("이정후", "이정후 새 타격코치", "마이데일리", now.minus(Duration.ofMinutes(5)));

        // when
        JsonNode body = counts(String.valueOf(leeId), now.plus(Duration.ofDays(1)).toString());

        // then
        Instant cut = Instant.parse(body.get("since").asString());
        assertThat(cut).isBetween(now, now.plus(Duration.ofMinutes(1)));
        assertThat(count(body, leeId)).isZero();
    }

    @Test
    @DisplayName("없는 선수 번호는 빠지고 겹친 번호는 한 번만 나온다")
    void unknownIdsAreLeftOutAndRepeatsCountOnce() throws Exception {
        // given
        Instant since = now.minus(Duration.ofDays(1));

        // when
        JsonNode body = counts(leeId + ",999999," + leeId + ",", since.toString());

        // then
        assertThat(body.get("counts")).hasSize(1);
        assertThat(body.get("counts").get(0).get("playerId").asLong()).isEqualTo(leeId);
    }

    @Test
    @DisplayName("시차를 붙인 시각도 같은 순간으로 읽는다")
    void sinceWithAnOffsetIsTheSameInstant() throws Exception {
        // given
        Instant since = now.minus(Duration.ofDays(1));
        save("이정후", "이정후 새 타격코치", "마이데일리", since.plus(Duration.ofHours(1)));
        // toString()은 초가 0이면 초를 빼서(19:54+09:00) API가 400으로 거절한다. 늘 초까지 적는다
        String kst = java.time.format.DateTimeFormatter.ISO_OFFSET_DATE_TIME.format(since.atOffset(java.time.ZoneOffset.ofHours(9)));

        // when
        JsonNode body = counts(String.valueOf(leeId), kst);

        // then
        assertThat(body.get("since").asString()).isEqualTo(since.toString());
        assertThat(count(body, leeId)).isEqualTo(1);
    }

    @ParameterizedTest(name = "ids={0}, since={1}")
    @CsvSource({
            "abc, 2026-12-10T15:00:00Z",
            "'', 2026-12-10T15:00:00Z",
            "'1,2,3,4,5,6,7,8,9,10,11,12,13,14,15,16,17,18,19,20,21', 2026-12-10T15:00:00Z",
            "1, yesterday",
            "1, 2026-12-10",
    })
    @DisplayName("선수 번호나 기준 시각 모양이 틀리면 400으로 답한다")
    void badInputIsBadRequest(String ids, String since) throws Exception {
        // when // then
        mockMvc.perform(get("/api/news/new-counts").param("ids", ids).param("since", since))
                .andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("선수 번호 20개까지는 받는다")
    void twentyIdsAreAccepted() throws Exception {
        // given
        StringBuilder ids = new StringBuilder(String.valueOf(leeId));
        for (int i = 1; i < 20; i++) {
            ids.append(',').append(900000 + i);
        }

        // when // then
        mockMvc.perform(get("/api/news/new-counts").param("ids", ids.toString()).param("since", now.toString()))
                .andExpect(status().isOk());
    }

    @Test
    @DisplayName("기준 시각을 빼면 400으로 답한다")
    void missingSinceIsBadRequest() throws Exception {
        // when // then
        mockMvc.perform(get("/api/news/new-counts").param("ids", String.valueOf(leeId)))
                .andExpect(status().isBadRequest());
    }

    private JsonNode counts(String ids, String since) throws Exception {
        String body = mockMvc.perform(get("/api/news/new-counts").param("ids", ids).param("since", since))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        return json.readTree(body);
    }

    private static int count(JsonNode body, long playerId) {
        for (JsonNode row : body.get("counts")) {
            if (row.get("playerId").asLong() == playerId) {
                return row.get("count").asInt();
            }
        }
        throw new AssertionError("no row for " + playerId);
    }

    private NewsArticle save(String subject, String title, String publisher, Instant publishedAt) {
        int n = ++seq;
        return news.save(new NewsArticle(subject, "https://news.example/new-" + n, "new" + n, title, publisher,
                publishedAt, publishedAt.plusSeconds(60)));
    }

    private void offTopic(NewsArticle article) {
        article.destinationsTagged("claude-haiku-5-5/v1", now, true, null);
        news.save(article);
    }
}
