package com.korleaguer.ingest;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.korleaguer.api.OpenApiSpec;
import com.korleaguer.config.NewsProperties;
import com.korleaguer.config.ResponseCaches;
import com.korleaguer.domain.AccountRepository;
import com.korleaguer.domain.AdminAudit;
import com.korleaguer.domain.AdminAuditRepository;
import com.korleaguer.domain.HighlightTitle;
import com.korleaguer.domain.HighlightTitleRepository;
import com.korleaguer.domain.NewsArticle;
import com.korleaguer.domain.NewsArticleRepository;
import com.korleaguer.domain.NewsBlockedHostRepository;
import com.korleaguer.domain.NewsDestination;
import com.korleaguer.domain.NewsDestinationRepository;
import com.korleaguer.member.SignedIn;
import com.korleaguer.support.CommittedDbTest;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.cache.CacheManager;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.session.Session;
import org.springframework.session.SessionRepository;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.nio.file.Files;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 관리자 콘텐츠 관리(/api/admin/content/**, 이슈 #530): 기사 숨기기·되살리기가 화면 API에서 실제로 빠지고 돌아오는지, 목록 거르기,
 * 거론 구단 지우기, 막은 사이트, 번역 고치기, 작업 기록 설명, 캐시 비우기, 응답이 명세대로인지. 실제 필터·세션 저장소·DB를 지난다.
 * 저장이 핵심이라 되돌리지 않는 DB를 쓴다. 계정·세션·작업 기록·기사·거론 구단·막은 사이트·번역 표는 샘플 줄이 없어 통째로 비운다.
 * 샘플 모드라 요약기는 꺼져 있다(요약을 실제로 붙이는 길은 NewsEnricherTest가 본다).
 */
@CommittedDbTest
@AutoConfigureMockMvc
class AdminContentTest {

    private static final String SUBJECT = "콘텐츠시험선수";
    private static final ObjectMapper JSON = new ObjectMapper();

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private AccountRepository accounts;
    @Autowired
    private SessionRepository<? extends Session> sessions;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private AdminAuditRepository audits;
    @Autowired
    private NewsArticleRepository articles;
    @Autowired
    private NewsDestinationRepository destinations;
    @Autowired
    private NewsBlockedHostRepository blockedHosts;
    @Autowired
    private HighlightTitleRepository titles;
    @Autowired
    private NewsProperties newsProperties;
    @Autowired
    private ResponseCaches caches;
    @Autowired
    private CacheManager cacheManager;

    private Cookie admin;
    private String publisher;

    @BeforeEach
    void setUp() {
        clear();
        admin = SignedIn.admin(accounts, sessions, "content-admin");
        publisher = newsProperties.publishers().stream().sorted().findFirst().orElseThrow();
    }

    @AfterEach
    void clear() {
        audits.deleteAllInBatch();
        accounts.deleteAll();
        jdbc.update("delete from SPRING_SESSION");
        destinations.deleteAllInBatch();
        articles.deleteAllInBatch();
        blockedHosts.deleteAllInBatch();
        titles.deleteAllInBatch();
    }

    @Test
    @DisplayName("관리자가 아닌 계정은 기사 목록도 숨기기도 못 하고 기사는 그대로 보인다")
    void membersCannotUseTheContentApi() throws Exception {
        // given
        Cookie member = SignedIn.member(accounts, sessions, "content-member");
        NewsArticle article = article("a", publisher);

        // when // then
        mockMvc.perform(get("/api/admin/content/articles").cookie(member)).andExpect(status().isForbidden());
        mockMvc.perform(post("/api/admin/content/articles/" + article.getId() + "/hide").cookie(member))
                .andExpect(status().isForbidden());
        assertThat(stored(article).isHidden()).isFalse();
    }

    @Test
    @DisplayName("숨긴 기사는 기사 페이지·선수 기사·거론 구단에서 빠지고 되살리면 다시 보인다")
    void aHiddenArticleLeavesEveryScreenUntilItIsRestored() throws Exception {
        // given
        NewsArticle article = article("a", publisher);
        destinations.save(new NewsDestination(article.getId(), "NYY", NewsDestination.Stance.LINKED));
        mockMvc.perform(get("/api/news/" + article.getId())).andExpect(status().isOk());

        // when
        mockMvc.perform(post("/api/admin/content/articles/" + article.getId() + "/hide").cookie(admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.hiddenAt").isNotEmpty());

        // then
        mockMvc.perform(get("/api/news/" + article.getId())).andExpect(status().isNotFound());
        assertThat(articles.findLatestShown(SUBJECT, List.of(publisher), PageRequest.of(0, 10))).isEmpty();
        assertThat(destinations.findMentions(SUBJECT, Instant.EPOCH, List.of(publisher))).isEmpty();
        assertThat(audits.findAll()).extracting(AdminAudit::getDetail)
                .containsExactly("기사 " + article.getId() + " 숨김: " + SUBJECT + " · 제목 a");

        // when
        mockMvc.perform(post("/api/admin/content/articles/" + article.getId() + "/unhide").cookie(admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.hiddenAt").doesNotExist());

        // then
        mockMvc.perform(get("/api/news/" + article.getId())).andExpect(status().isOk());
        assertThat(articles.findLatestShown(SUBJECT, List.of(publisher), PageRequest.of(0, 10))).hasSize(1);
        assertThat(destinations.findMentions(SUBJECT, Instant.EPOCH, List.of(publisher))).hasSize(1);
    }

    @Test
    @DisplayName("수집이 숨기기 전에 읽어 둔 기사를 저장해도 관리자가 숨긴 것은 그대로다")
    void aCollectorSavingAnOlderCopyKeepsTheArticleHidden() throws Exception {
        // given: 수집이 기사를 읽어 두고 AI를 부르는 동안 관리자가 숨긴다
        NewsArticle article = article("a", publisher);
        NewsArticle readByCollector = articles.findById(article.getId()).orElseThrow();
        mockMvc.perform(post("/api/admin/content/articles/" + article.getId() + "/hide").cookie(admin))
                .andExpect(status().isOk());

        // when: 수집이 읽어 둔 기사(숨기기 전)를 저장한다
        readByCollector.enrichFailed(Instant.now());
        articles.save(readByCollector);

        // then
        NewsArticle stored = articles.findById(article.getId()).orElseThrow();
        assertThat(stored.isHidden()).isTrue();
        assertThat(stored.getEnrichAttempts()).isEqualTo(1);
        mockMvc.perform(get("/api/news/" + article.getId())).andExpect(status().isNotFound());
    }

    @Test
    @DisplayName("기사를 숨기면 기사가 나오는 홈·선수 페이지 캐시를 바로 비운다")
    void hidingAnArticleClearsTheNewsCachesAtOnce() throws Exception {
        // given
        NewsArticle article = article("a", publisher);
        caches.clearIfDataChanged("시험 준비"); // 준비하며 쓴 기사로는 지우지 않게 맞춰 둔다
        cacheManager.getCache(ResponseCaches.HOME_CACHE).put("콘텐츠시험", "옛 응답");
        cacheManager.getCache(ResponseCaches.PLAYER_CACHE).put("콘텐츠시험", "옛 응답");

        // when
        mockMvc.perform(post("/api/admin/content/articles/" + article.getId() + "/hide").cookie(admin))
                .andExpect(status().isOk());

        // then
        assertThat(cacheManager.getCache(ResponseCaches.HOME_CACHE).get("콘텐츠시험")).isNull();
        assertThat(cacheManager.getCache(ResponseCaches.PLAYER_CACHE).get("콘텐츠시험")).isNull();
    }

    @Test
    @DisplayName("기사 목록은 늦게 받은 순이고 선수·요약 포기·숨김으로 거르며 30건씩 넘긴다")
    void theArticleListFiltersAndPages() throws Exception {
        // given
        NewsArticle first = article("first", publisher);
        NewsArticle givenUp = article("given-up", publisher);
        for (int i = 0; i < NewsArticle.ENRICH_ATTEMPTS; i++) {
            givenUp.enrichFailed(Instant.now());
        }
        articles.save(givenUp);
        NewsArticle twoFailures = article("two-failures", publisher);
        twoFailures.enrichFailed(Instant.now());
        twoFailures.enrichFailed(Instant.now());
        articles.save(twoFailures);
        NewsArticle hidden = articles.save(new NewsArticle("다른시험선수", "https://example.com/h", "h", "제목 h", publisher,
                Instant.now(), Instant.now()));
        articles.hide(hidden.getId(), Instant.now());

        // when // then
        assertThat(ids(get("/api/admin/content/articles").param("subject", SUBJECT)))
                .containsExactly(twoFailures.getId(), givenUp.getId(), first.getId());
        assertThat(ids(get("/api/admin/content/articles").param("givenUp", "true"))).containsExactly(givenUp.getId());
        assertThat(ids(get("/api/admin/content/articles").param("hidden", "true"))).containsExactly(hidden.getId());
        JsonNode all = body(get("/api/admin/content/articles"));
        assertThat(all.path("subjects")).extracting(JsonNode::asText).containsExactly("다른시험선수", SUBJECT);
        assertThat(all.path("articles").get(2).path("summaryGivenUp").asBoolean()).isTrue();
        assertThat(all.path("articles").get(1).path("summaryGivenUp").asBoolean()).isFalse();
        assertThat(all.path("next").isNull()).isTrue();
    }

    @Test
    @DisplayName("기사가 30건을 넘으면 다음 쪽 번호를 주고 그 번호로 나머지를 받는다")
    void moreThanOnePageOfArticlesIsPaged() throws Exception {
        // given
        List<Long> made = new ArrayList<>();
        for (int i = 0; i < AdminContentController.ARTICLES_PAGE + 1; i++) {
            made.add(article("p" + i, publisher).getId());
        }

        // when
        JsonNode firstPage = body(get("/api/admin/content/articles"));
        long next = firstPage.path("next").asLong();
        List<Long> rest = ids(get("/api/admin/content/articles").param("before", Long.toString(next)));

        // then
        assertThat(firstPage.path("articles")).hasSize(AdminContentController.ARTICLES_PAGE);
        assertThat(next).isEqualTo(made.get(1));
        assertThat(rest).containsExactly(made.getFirst());
    }

    @Test
    @DisplayName("잘못 붙은 거론 구단 한 줄만 지우고 남은 구단과 함께 그 기사를 돌려준다")
    void aWrongDestinationIsRemovedAlone() throws Exception {
        // given
        NewsArticle article = article("a", publisher);
        NewsDestination wrong = destinations.save(new NewsDestination(article.getId(), "NYY", NewsDestination.Stance.LINKED));
        destinations.save(new NewsDestination(article.getId(), "BOS", NewsDestination.Stance.DOUBTED));

        // when
        mockMvc.perform(delete("/api/admin/content/destinations/" + wrong.getId()).cookie(admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(article.getId()))
                .andExpect(jsonPath("$.destinations.length()").value(1))
                .andExpect(jsonPath("$.destinations[0].team").value("BOS"));

        // then
        assertThat(destinations.findByArticleIdOrderByIdAsc(article.getId())).extracting(NewsDestination::getTeam)
                .containsExactly("BOS");
        assertThat(audits.findAll()).extracting(AdminAudit::getDetail)
                .containsExactly("거론 구단 NYY 지움(기사 " + article.getId() + ")");
        mockMvc.perform(delete("/api/admin/content/destinations/" + wrong.getId()).cookie(admin))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error").value("destination not found"));
    }

    @Test
    @DisplayName("요약기가 꺼져 있으면 다시 요약은 200으로 까닭을 알리고 기사는 그대로 둔다")
    void resummarizingWithoutASummarizerTellsWhy() throws Exception {
        // given
        NewsArticle article = article("a", publisher);

        // when // then
        mockMvc.perform(post("/api/admin/content/articles/" + article.getId() + "/resummarize").cookie(admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.outcome").value("OFF"))
                .andExpect(jsonPath("$.reason").value("요약기가 꺼져 있습니다(샘플 모드이거나, AI 키가 없거나, 키가 거절돼 쉬는 중입니다)"))
                .andExpect(jsonPath("$.article.id").value(article.getId()));
        assertThat(stored(article).getEnrichAttempts()).isZero();
        assertThat(audits.findAll()).extracting(AdminAudit::getDetail).singleElement().asString()
                .startsWith("기사 " + article.getId() + " 요약 다시 만들기: OFF");
        mockMvc.perform(post("/api/admin/content/articles/999999999/resummarize").cookie(admin))
                .andExpect(status().isNotFound());
    }

    @Test
    @DisplayName("사이트를 막으면 이름을 소문자로 맞춰 기간과 함께 넣고, 맞지 않는 이름과 기간은 400, 풀면 목록에서 빠진다")
    void blockedHostsCanBeAddedAndRemoved() throws Exception {
        // given
        Instant before = Instant.now();

        // when
        JsonNode added = body(post("/api/admin/content/blocked-hosts").contentType(MediaType.APPLICATION_JSON)
                .content("{\"host\":\" News.Example.COM \",\"days\":7}"));

        // then
        assertThat(added.path("hosts")).hasSize(1);
        assertThat(added.path("hosts").get(0).path("host").asText()).isEqualTo("news.example.com");
        assertThat(added.path("hosts").get(0).path("active").asBoolean()).isTrue();
        assertThat(blockedHosts.findById("news.example.com")).hasValueSatisfying(h -> assertThat(h.getBlockedUntil())
                .isBetween(before.plus(Duration.ofDays(7)), Instant.now().plus(Duration.ofDays(7))));
        for (String bad : List.of("{\"host\":\"not a host\",\"days\":7}", "{\"host\":\"localhost\",\"days\":7}",
                "{\"host\":\"news.example.com\",\"days\":0}", "{\"host\":\"news.example.com\",\"days\":366}")) {
            mockMvc.perform(post("/api/admin/content/blocked-hosts").cookie(admin)
                    .contentType(MediaType.APPLICATION_JSON).content(bad)).andExpect(status().isBadRequest());
        }

        // when
        JsonNode removed = body(delete("/api/admin/content/blocked-hosts/news.example.com"));

        // then
        assertThat(removed.path("hosts")).isEmpty();
        assertThat(blockedHosts.count()).isZero();
        mockMvc.perform(delete("/api/admin/content/blocked-hosts/news.example.com").cookie(admin))
                .andExpect(status().isNotFound());
        assertThat(audits.findAll()).extracting(AdminAudit::getDetail)
                .contains("사이트 news.example.com 기사 페이지 7일 막음", "사이트 news.example.com 막기 풀음");
    }

    @Test
    @DisplayName("번역을 글자로 찾고 고치면 관리자가 고친 번역으로 남고, 비었거나 100자를 넘으면 400이다")
    void highlightTitlesCanBeSearchedAndCorrected() throws Exception {
        // given
        HighlightTitle homer = translated("Jung Hoo Lee's solo homer", "이정후 솔로 홈련");
        translated("Ha-Seong Kim's RBI double", "김하성 적시 2루타");

        // when // then
        JsonNode found = body(get("/api/admin/content/highlight-titles").param("q", "HOMER"));
        assertThat(found.path("titles")).extracting(t -> t.path("titleEn").asText())
                .containsExactly("Jung Hoo Lee's solo homer");
        assertThat(body(get("/api/admin/content/highlight-titles").param("q", "2루타")).path("titles")).hasSize(1);
        assertThat(body(get("/api/admin/content/highlight-titles").param("q", "100%")).path("titles")).isEmpty();

        // when
        JsonNode corrected = body(put("/api/admin/content/highlight-titles/" + homer.getId())
                .contentType(MediaType.APPLICATION_JSON).content("{\"titleKo\":\" 이정후 솔로 홈런 \"}"));

        // then
        assertThat(corrected.path("titleKo").asText()).isEqualTo("이정후 솔로 홈런");
        assertThat(corrected.path("corrected").asBoolean()).isTrue();
        assertThat(titles.findById(homer.getId())).hasValueSatisfying(t -> {
            assertThat(t.getTitleKo()).isEqualTo("이정후 솔로 홈런");
            assertThat(t.getPromptVersion()).isEqualTo(HighlightTitle.CORRECTED);
        });
        assertThat(audits.findAll()).extracting(AdminAudit::getDetail)
                .containsExactly("하이라이트 제목 번역 " + homer.getId() + " 고침: 이정후 솔로 홈련 → 이정후 솔로 홈런");
        for (String bad : List.of("{\"titleKo\":\"  \"}", "{\"titleKo\":\"" + "가".repeat(101) + "\"}")) {
            mockMvc.perform(put("/api/admin/content/highlight-titles/" + homer.getId()).cookie(admin)
                    .contentType(MediaType.APPLICATION_JSON).content(bad)).andExpect(status().isBadRequest());
        }
    }

    @Test
    @DisplayName("관리자 콘텐츠 응답은 명세(openapi.json)와 모양이 같다")
    void responsesMatchTheSpec() throws Exception {
        // given
        NewsArticle article = article("a", publisher);
        destinations.save(new NewsDestination(article.getId(), "NYY", NewsDestination.Stance.LINKED));
        translated("Jung Hoo Lee's solo homer", "이정후 솔로 홈런");
        JsonNode spec = JSON.readTree(Files.readString(OpenApiSpec.FILE));
        List<String> errors = new ArrayList<>();

        // when
        check(spec, errors, "/api/admin/content/articles", "get", get("/api/admin/content/articles"));
        check(spec, errors, "/api/admin/content/articles/{id}/hide", "post",
                post("/api/admin/content/articles/" + article.getId() + "/hide"));
        check(spec, errors, "/api/admin/content/articles/{id}/resummarize", "post",
                post("/api/admin/content/articles/" + article.getId() + "/resummarize"));
        check(spec, errors, "/api/admin/content/blocked-hosts", "post", post("/api/admin/content/blocked-hosts")
                .contentType(MediaType.APPLICATION_JSON).content("{\"host\":\"news.example.com\",\"days\":3}"));
        check(spec, errors, "/api/admin/content/blocked-hosts", "get", get("/api/admin/content/blocked-hosts"));
        check(spec, errors, "/api/admin/content/highlight-titles", "get", get("/api/admin/content/highlight-titles"));
        mockMvc.perform(delete("/api/admin/content/blocked-hosts/news.example.com").cookie(admin))
                .andExpect(status().isOk());

        // then
        assertThat(errors).isEmpty();
    }

    private void check(JsonNode spec, List<String> errors, String path, String method,
                       MockHttpServletRequestBuilder request) throws Exception {
        MockHttpServletResponse response = mockMvc.perform(request.cookie(admin)).andReturn().getResponse();
        assertThat(response.getStatus()).as(path).isEqualTo(200);
        errors.addAll(OpenApiSpec.mismatches(spec, path, method, 200, JSON.readTree(response.getContentAsByteArray())));
    }

    private NewsArticle article(String slug, String publisher) {
        Instant at = Instant.now();
        return articles.save(new NewsArticle(SUBJECT, "https://example.com/" + slug, slug, "제목 " + slug, publisher, at, at));
    }

    private NewsArticle stored(NewsArticle article) {
        return articles.findById(article.getId()).orElseThrow();
    }

    private HighlightTitle translated(String english, String korean) {
        HighlightTitle title = new HighlightTitle(english);
        title.translated(korean, "fake/t1", Instant.now());
        return titles.save(title);
    }

    private JsonNode body(MockHttpServletRequestBuilder request)
            throws Exception {
        MockHttpServletResponse response = mockMvc.perform(request.cookie(admin)).andReturn().getResponse();
        assertThat(response.getStatus()).isEqualTo(200);
        return JSON.readTree(response.getContentAsByteArray());
    }

    private List<Long> ids(MockHttpServletRequestBuilder request)
            throws Exception {
        List<Long> ids = new ArrayList<>();
        body(request).path("articles").forEach(a -> ids.add(a.path("id").asLong()));
        return ids;
    }
}
