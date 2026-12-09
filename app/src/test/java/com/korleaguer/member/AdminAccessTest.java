package com.korleaguer.member;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.korleaguer.api.OpenApiSpec;
import com.korleaguer.domain.Account;
import com.korleaguer.domain.AccountRepository;
import com.korleaguer.domain.AdminAudit;
import com.korleaguer.domain.AdminAuditRepository;
import com.korleaguer.domain.IngestKind;
import com.korleaguer.domain.IngestLog;
import com.korleaguer.domain.IngestLogRepository;
import com.korleaguer.domain.IngestStatus;
import com.korleaguer.domain.NewsArticle;
import com.korleaguer.domain.NewsArticleRepository;
import com.korleaguer.domain.NewsDestinationRepository;
import com.korleaguer.support.CommittedDbTest;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.session.FindByIndexNameSessionRepository;
import org.springframework.session.Session;
import org.springframework.session.SessionRepository;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 관리자 주소(/api/admin/**)를 막는지, 관리자 작업이 기록에 남는지, 대시보드가 DB의 숫자를 그대로 주는지(이슈 #526).
 * 실제 필터·세션 저장소·DB를 지난다. 로그인은 공급자 흐름 대신 로그인이 끝난 뒤와 같은 세션(계정 번호 하나)을 직접 만든다.
 * 기록이 실제로 저장되는지가 핵심이라 되돌리지 않는 DB를 쓴다. 계정·세션·작업 기록·기사 표는 샘플 줄이 없어 통째로 비우고,
 * 샘플 줄이 있는 수집 기록 표는 이 클래스가 만든 줄({@link #MARK}로 시작하는 message)만 앞뒤로 지운다.
 * <p>
 * 바꾸는 관리자 주소가 아직 없어서, 이 클래스 안에만 있는 시험용 주소({@link Probe})로 기록을 본다.
 */
@CommittedDbTest
@AutoConfigureMockMvc
@Import(AdminAccessTest.Probe.class)
class AdminAccessTest {

    /** 이 클래스가 만든 수집 기록의 message 앞부분. 샘플 수집이 남기는 기록과 겹치지 않는다 */
    private static final String MARK = "관리자시험";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private AccountRepository accounts;

    @Autowired
    private AdminAuditRepository audits;

    @Autowired
    private IngestLogRepository ingestLogs;

    @Autowired
    private NewsArticleRepository articles;

    @Autowired
    private NewsDestinationRepository destinations;

    @Autowired
    private SessionRepository<? extends Session> sessions;

    @Autowired
    private JdbcTemplate jdbc;

    @BeforeEach
    void clear() {
        audits.deleteAllInBatch();
        accounts.deleteAll();
        jdbc.update("delete from SPRING_SESSION");
        destinations.deleteAllInBatch();
        articles.deleteAllInBatch();
        removeOwnIngestLogs();
    }

    @AfterEach
    void removeOwnRows() {
        audits.deleteAllInBatch();
        accounts.deleteAll();
        jdbc.update("delete from SPRING_SESSION");
        removeOwnIngestLogs();
    }

    @Test
    @DisplayName("로그인하지 않으면 관리자 주소는 401이고 작업 기록도 남지 않는다")
    void anonymousIsUnauthorized() throws Exception {
        // when // then
        mockMvc.perform(get("/api/admin/dashboard")).andExpect(status().isUnauthorized());
        mockMvc.perform(post("/api/admin/test/probe")).andExpect(status().isUnauthorized());
        assertThat(audits.count()).isZero();
    }

    @Test
    @DisplayName("관리자가 아닌 계정으로 로그인하면 관리자 주소는 403이고 작업 기록도 남지 않는다")
    void memberIsForbidden() throws Exception {
        // given
        Cookie member = signedIn(newAccount("member", false));

        // when // then
        mockMvc.perform(get("/api/admin/dashboard").cookie(member)).andExpect(status().isForbidden());
        mockMvc.perform(post("/api/admin/test/probe").cookie(member)).andExpect(status().isForbidden());
        assertThat(audits.count()).isZero();
    }

    @Test
    @DisplayName("로그인 상태(/api/me)에 관리자인지가 함께 나온다")
    void meTellsAdmin() throws Exception {
        // given
        Cookie admin = signedIn(newAccount("admin", true));
        Cookie member = signedIn(newAccount("member", false));

        // when // then
        mockMvc.perform(get("/api/me").cookie(admin)).andExpect(jsonPath("$.admin").value(true));
        mockMvc.perform(get("/api/me").cookie(member)).andExpect(jsonPath("$.admin").value(false));
    }

    @Test
    @DisplayName("관리자 역할을 빼면 이미 로그인한 세션도 다음 요청부터 403이다")
    void roleIsReadOnEveryRequest() throws Exception {
        // given
        long accountId = newAccount("demoted", true);
        Cookie admin = signedIn(accountId);
        mockMvc.perform(get("/api/admin/dashboard").cookie(admin)).andExpect(status().isOk());

        // when
        jdbc.update("update account set role = 'USER' where id = ?", accountId);

        // then
        mockMvc.perform(get("/api/admin/dashboard").cookie(admin)).andExpect(status().isForbidden());
    }

    @Test
    @DisplayName("관리자 계정이 지워지면 남은 세션으로는 관리자 주소에 들어올 수 없다")
    void deletedAdminIsForbidden() throws Exception {
        // given
        long accountId = newAccount("gone", true);
        Cookie admin = signedIn(accountId);

        // when
        jdbc.update("delete from account where id = ?", accountId);

        // then
        mockMvc.perform(get("/api/admin/dashboard").cookie(admin)).andExpect(status().isForbidden());
    }

    @Test
    @DisplayName("관리자가 바꾸는 요청을 보내면 누가·무엇을·결과·설명이 작업 기록에 남는다")
    void recordsAdminChange() throws Exception {
        // given
        long accountId = newAccount("admin", true);
        Cookie admin = signedIn(accountId);
        Instant before = Instant.now();

        // when
        mockMvc.perform(post("/api/admin/test/probe?id=7").cookie(admin)).andExpect(status().isOk());

        // then
        List<AdminAudit> saved = audits.findAll();
        assertThat(saved).hasSize(1);
        AdminAudit audit = saved.getFirst();
        assertThat(audit.getAccountId()).isEqualTo(accountId);
        assertThat(audit.getMethod()).isEqualTo("POST");
        assertThat(audit.getPath()).isEqualTo("/api/admin/test/probe?id=7");
        assertThat(audit.getStatus()).isEqualTo(200);
        assertThat(audit.getDetail()).isEqualTo("시험 대상 7 바꿈");
        assertThat(audit.getCreatedAt()).isBetween(before.minusSeconds(1), Instant.now().plusSeconds(1));
    }

    @Test
    @DisplayName("관리자 요청이 실패해도 그 응답 코드로 작업 기록에 남는다")
    void recordsFailedChange() throws Exception {
        // given
        Cookie admin = signedIn(newAccount("admin", true));

        // when
        mockMvc.perform(post("/api/admin/test/conflict").cookie(admin)).andExpect(status().isConflict());

        // then
        assertThat(audits.findAll()).singleElement()
                .satisfies(audit -> assertThat(audit.getStatus()).isEqualTo(409))
                .satisfies(audit -> assertThat(audit.getDetail()).isNull());
    }

    @Test
    @DisplayName("관리자가 읽기만 하면(GET) 작업 기록에 남지 않는다")
    void doesNotRecordReads() throws Exception {
        // given
        Cookie admin = signedIn(newAccount("admin", true));

        // when
        mockMvc.perform(get("/api/admin/test/probe").cookie(admin)).andExpect(status().isOk());
        mockMvc.perform(get("/api/admin/dashboard").cookie(admin)).andExpect(status().isOk());

        // then
        assertThat(audits.count()).isZero();
    }

    @Test
    @DisplayName("관리자 주소 /api/admin 자체로 온 바꾸는 요청도 남고, 이름만 비슷한 /api/administrator는 남지 않는다")
    void recordsAdminRootButNotLookalike() throws Exception {
        // given
        Cookie admin = signedIn(newAccount("admin", true));

        // when
        mockMvc.perform(post("/api/admin").cookie(admin)).andExpect(status().isOk());
        mockMvc.perform(post("/api/administrator").cookie(admin)).andExpect(status().isOk());

        // then
        assertThat(audits.findAll()).singleElement()
                .satisfies(audit -> assertThat(audit.getPath()).isEqualTo("/api/admin"));
    }

    @Test
    @DisplayName("관리자 주소의 글자를 퍼센트로 써서 보낸 바꾸는 요청도 작업 기록에 남는다")
    void recordsPercentEncodedAdminPath() throws Exception {
        // given
        Cookie admin = signedIn(newAccount("admin", true));

        // when: 권한 검사와 컨트롤러는 주소를 풀어서('%61' → 'a') 관리자 주소로 본다
        mockMvc.perform(post(URI.create("/api/%61dmin/test/probe?id=7")).cookie(admin)).andExpect(status().isOk());

        // then
        assertThat(audits.findAll()).singleElement()
                .satisfies(audit -> assertThat(audit.getPath()).isEqualTo("/api/%61dmin/test/probe?id=7"))
                .satisfies(audit -> assertThat(audit.getDetail()).isEqualTo("시험 대상 7 바꿈"));
    }

    @Test
    @DisplayName("관리자 주소가 아닌 곳의 바꾸는 요청은 관리자가 보내도 작업 기록에 남지 않는다")
    void recordsOnlyAdminPaths() throws Exception {
        // given
        Cookie admin = signedIn(newAccount("admin", true));

        // when
        mockMvc.perform(post("/api/me/logout").cookie(admin)).andExpect(status().isNoContent());

        // then
        assertThat(audits.count()).isZero();
    }

    @Test
    @DisplayName("로컬 개발용 관리자 로그인 주소는 켜지 않으면 없다(운영도 켜지 않는다)")
    void noLocalAdminLoginByDefault() throws Exception {
        // when // then
        mockMvc.perform(get("/dev/login/admin")).andExpect(status().isNotFound());
        assertThat(accounts.count()).isZero();
    }

    @Test
    @DisplayName("대시보드는 회원 수·최근 7일 가입·로그인 세션·공급자별 수를 DB에서 센다")
    void countsMembers() throws Exception {
        // given
        Instant now = Instant.now();
        Cookie admin = signedIn(newAccount("admin", true));
        signedIn(newAccount("kakao-member", false));
        accounts.save(new Account(Account.Provider.GOOGLE, "google-recent", now.minus(Duration.ofDays(7)).plus(Duration.ofHours(1))));
        accounts.save(new Account(Account.Provider.GOOGLE, "google-old", now.minus(Duration.ofDays(7)).minus(Duration.ofHours(1))));
        anonymousSession();

        // when // then
        mockMvc.perform(get("/api/admin/dashboard").cookie(admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.members.total").value(4))
                .andExpect(jsonPath("$.members.kakao").value(2))
                .andExpect(jsonPath("$.members.google").value(2))
                .andExpect(jsonPath("$.members.joinedLast7Days").value(3))
                .andExpect(jsonPath("$.members.loggedInSessions").value(2));
    }

    @Test
    @DisplayName("대시보드는 최근 24시간에 받은 기사와, 그 가운데 요약을 세 번 실패해 포기한 기사를 센다")
    void countsNews() throws Exception {
        // given
        Instant now = Instant.now();
        Cookie admin = signedIn(newAccount("admin", true));
        article("summarized", now.minus(Duration.ofHours(1)), true, 0);
        article("gave-up", now.minus(Duration.ofHours(23)), false, 3);
        article("retrying", now.minus(Duration.ofHours(3)), false, 2);
        article("waiting", now.minus(Duration.ofHours(2)), false, 0);
        article("old-gave-up", now.minus(Duration.ofHours(25)), false, 3);

        // when // then
        mockMvc.perform(get("/api/admin/dashboard").cookie(admin))
                .andExpect(jsonPath("$.news.fetchedLast24h").value(4))
                .andExpect(jsonPath("$.news.summaryFailedLast24h").value(1));
    }

    @Test
    @DisplayName("대시보드는 가장 최근 수집과 최근 7일 안의 실패·막힘 수집을 늦은 순으로 보인다")
    void showsIngestRuns() throws Exception {
        // given
        Instant now = Instant.now();
        Cookie admin = signedIn(newAccount("admin", true));
        ingestLog(IngestStatus.FAILED, now.minus(Duration.ofDays(8)), MARK + " 오래된 실패");
        ingestLog(IngestStatus.BLOCKED, now.minus(Duration.ofDays(6)), MARK + " 막힘");
        ingestLog(IngestStatus.FAILED, now.minus(Duration.ofHours(1)), MARK + " 실패");
        ingestLog(IngestStatus.SUCCESS, now.plus(Duration.ofMinutes(1)), MARK + " 가장 최근");

        // when // then
        mockMvc.perform(get("/api/admin/dashboard").cookie(admin))
                .andExpect(jsonPath("$.ingest.latest.message").value(MARK + " 가장 최근"))
                .andExpect(jsonPath("$.ingest.latest.status").value("SUCCESS"))
                .andExpect(jsonPath("$.ingest.recentFailures[0].message").value(MARK + " 실패"))
                .andExpect(jsonPath("$.ingest.recentFailures[1].message").value(MARK + " 막힘"))
                .andExpect(jsonPath("$.ingest.recentFailures[?(@.message == '" + MARK + " 오래된 실패')]").isEmpty());
    }

    @Test
    @DisplayName("대시보드 응답은 명세(openapi.json)대로이고 최근 관리자 작업을 보인다")
    void dashboardMatchesSpec() throws Exception {
        // given
        Cookie admin = signedIn(newAccount("admin", true));
        mockMvc.perform(post("/api/admin/test/probe?id=3").cookie(admin)).andExpect(status().isOk());

        // when
        MockHttpServletResponse response = mockMvc.perform(get("/api/admin/dashboard").cookie(admin)).andReturn().getResponse();

        // then
        ObjectMapper json = new ObjectMapper();
        JsonNode body = json.readTree(response.getContentAsByteArray());
        JsonNode spec = json.readTree(Files.readString(OpenApiSpec.FILE));
        assertThat(response.getStatus()).isEqualTo(200);
        assertThat(OpenApiSpec.mismatches(spec, "/api/admin/dashboard", "get", 200, body)).isEmpty();
        assertThat(body.path("recentAdminActions").get(0).path("detail").asText()).isEqualTo("시험 대상 3 바꿈");
    }

    @Test
    @DisplayName("90일로 로그인해 둔 관리자가 관리자 주소를 쓰면 그 세션은 14일로 줄고, 관리자가 아닌 계정의 세션은 90일 그대로다")
    void usingAnAdminAddressShortensOnlyTheAdminSession() throws Exception {
        // given
        long adminId = newAccount("3901230001", true);
        long memberId = newAccount("3901230002", false);
        Cookie admin = signedIn(adminId);
        Cookie member = signedIn(memberId);

        // when
        mockMvc.perform(get("/api/admin/dashboard").cookie(admin)).andExpect(status().isOk());
        mockMvc.perform(get("/api/admin/dashboard").cookie(member)).andExpect(status().isForbidden());

        // then
        assertThat(idleSeconds(adminId)).isEqualTo(14 * 24 * 60 * 60);
        assertThat(idleSeconds(memberId)).isEqualTo(90 * 24 * 60 * 60);
    }

    @Test
    @DisplayName("14일보다 짧게 남는 관리자 세션은 관리자 주소를 써도 늘어나지 않는다")
    void usingAnAdminAddressNeverLengthensASession() throws Exception {
        // given
        long adminId = newAccount("3901230003", true);
        Cookie admin = signedIn(adminId);
        jdbc.update("update SPRING_SESSION set MAX_INACTIVE_INTERVAL = ? where PRINCIPAL_NAME = ?",
                24 * 60 * 60, Long.toString(adminId));

        // when
        mockMvc.perform(get("/api/admin/dashboard").cookie(admin)).andExpect(status().isOk());

        // then
        assertThat(idleSeconds(adminId)).isEqualTo(24 * 60 * 60);
    }

    /** 이 계정의 세션이 쓰지 않고 지나도 유지되는 시간(초) */
    private int idleSeconds(long accountId) {
        return jdbc.queryForObject("select MAX_INACTIVE_INTERVAL from SPRING_SESSION where PRINCIPAL_NAME = ?",
                Integer.class, Long.toString(accountId));
    }

    private long newAccount(String subject, boolean admin) {
        Account account = new Account(Account.Provider.KAKAO, subject, Instant.now());
        if (admin) {
            account.grantAdmin();
        }
        return accounts.save(account).getId();
    }

    /** 로그인이 끝난 뒤와 같은 세션을 만들고 그 쿠키를 준다(AccountSession.logIn이 적는 것과 같은 값) */
    private Cookie signedIn(long accountId) {
        String sessionId = saveSession(sessions, accountId);
        return new Cookie("kl_session", Base64.getEncoder().encodeToString(sessionId.getBytes(StandardCharsets.UTF_8)));
    }

    private static <S extends Session> String saveSession(SessionRepository<S> repository, long accountId) {
        S session = repository.createSession();
        session.setAttribute(AccountSession.ACCOUNT_ID, accountId);
        session.setAttribute(FindByIndexNameSessionRepository.PRINCIPAL_NAME_INDEX_NAME, Long.toString(accountId));
        session.setMaxInactiveInterval(AccountSession.LOGGED_IN);
        repository.save(session);
        return session.getId();
    }

    /** 로그인하지 않은 세션(공급자에 다녀오는 동안의 세션처럼 계정 번호가 없다) */
    private void anonymousSession() {
        saveAnonymous(sessions);
    }

    private static <S extends Session> void saveAnonymous(SessionRepository<S> repository) {
        S session = repository.createSession();
        session.setAttribute("다녀오는중", "yes");
        repository.save(session);
    }

    /** summarized면 요약을 붙이고, 아니면 failures번 요약에 실패한 기사 */
    private void article(String slug, Instant fetchedAt, boolean summarized, int failures) {
        NewsArticle article = new NewsArticle("관리자시험선수", "https://example.com/" + slug, slug, slug, "example.com",
                fetchedAt, fetchedAt);
        for (int i = 0; i < failures; i++) {
            article.enrichFailed(fetchedAt);
        }
        if (summarized) {
            article.enriched(null, "제목", "요약", "model/v1", fetchedAt);
        }
        articles.save(article);
    }

    private void ingestLog(IngestStatus status, Instant startedAt, String message) {
        IngestLog log = IngestLog.start(IngestKind.SCHEDULED, startedAt);
        log.finish(status, message, 0, startedAt.plusSeconds(1));
        ingestLogs.save(log);
    }

    private void removeOwnIngestLogs() {
        jdbc.update("delete from ingest_log where message like ?", MARK + "%");
    }

    /** 이 테스트 문맥에만 있는 시험용 관리자 주소. 바꾸는 관리자 주소가 생기기 전까지 작업 기록을 볼 자리다 */
    @RestController
    static class Probe {

        @PostMapping("/api/admin/test/probe")
        void change(HttpServletRequest request) {
            request.setAttribute(AdminAudit.DETAIL, "시험 대상 " + request.getParameter("id") + " 바꿈");
        }

        @GetMapping("/api/admin/test/probe")
        void read() {
        }

        @PostMapping({"/api/admin", "/api/administrator"})
        void root() {
        }

        @PostMapping("/api/admin/test/conflict")
        void conflict() {
            throw new ResponseStatusException(HttpStatus.CONFLICT);
        }
    }
}
