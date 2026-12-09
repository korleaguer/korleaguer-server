package com.korleaguer.member;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.korleaguer.api.OpenApiSpec;
import com.korleaguer.domain.Account;
import com.korleaguer.domain.AccountRepository;
import com.korleaguer.domain.AdminAudit;
import com.korleaguer.domain.AdminAuditRepository;
import com.korleaguer.domain.Player;
import com.korleaguer.domain.PlayerRepository;
import com.korleaguer.support.CommittedDbTest;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.session.FindByIndexNameSessionRepository;
import org.springframework.session.Session;
import org.springframework.session.SessionRepository;
import org.springframework.test.context.bean.override.convention.TestBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 관리자 회원 관리(이슈 #528): 목록·한 명 보기·로그인 끊기·대리 탈퇴·관리자 지정과 해제를 실제 필터·세션 저장소·DB로 지난다.
 * 로그인은 공급자 흐름 대신 로그인이 끝난 뒤와 같은 세션(계정 번호 하나)을 직접 만든다(AdminAccessTest와 같다).
 * 지우고 바꾼 것이 실제로 DB에 남는지가 핵심이라 되돌리지 않는 DB를 쓴다. 계정·세션·작업 기록 표는 샘플 줄이 없어 통째로 비우고,
 * 샘플 줄이 있는 선수 표는 이 클래스가 만든 선수({@link #PLAYER}로 시작하는 이름)만 앞뒤로 지운다.
 * 카카오 연결 끊기는 HTTP까지 LoginFlowTest가 보므로 여기서는 부른 기록만 남기는 가짜로 바꾼다.
 */
@CommittedDbTest
@AutoConfigureMockMvc
class AdminMembersTest {

    private static final String PLAYER = "회원관리시험선수";

    /** 동시 요청 시험을 되풀이하는 횟수 */
    private static final int ROUNDS = 20;

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private AccountRepository accounts;

    @Autowired
    private PlayerRepository players;

    @Autowired
    private AdminAuditRepository audits;

    @Autowired
    private SessionRepository<? extends Session> sessions;

    @Autowired
    private MemberAdministration administration;

    @Autowired
    private TransactionTemplate transactions;

    @Autowired
    private JdbcTemplate jdbc;

    @TestBean
    private ProviderUnlink providerUnlink;

    static ProviderUnlink providerUnlink() {
        return new RecordingUnlink();
    }

    @BeforeEach
    void clear() {
        removeOwnRows();
        unlinks().clear();
    }

    @AfterEach
    void removeOwnRows() {
        audits.deleteAllInBatch();
        accounts.deleteAll();
        jdbc.update("delete from SPRING_SESSION");
        players.deleteAll(players.findAll().stream().filter(p -> p.getNameKo().startsWith(PLAYER)).toList());
    }

    @Test
    @DisplayName("관리자가 아니면 회원 목록은 403이다")
    void memberCannotList() throws Exception {
        // given
        Cookie member = signedIn(account(Account.Provider.KAKAO, "member", false, Instant.now()));

        // when // then
        mockMvc.perform(get("/api/admin/members").cookie(member)).andExpect(status().isForbidden());
    }

    @Test
    @DisplayName("회원 목록은 가입이 늦은 순이고, 회원번호는 앞 네 글자만, 내 선수 수와 끝나지 않은 로그인 세션 수가 함께 나온다")
    void listsMembers() throws Exception {
        // given
        Instant now = Instant.now();
        long admin = account(Account.Provider.KAKAO, "3901234567", true, now.minus(Duration.ofDays(30)));
        long fan = account(Account.Provider.GOOGLE, "117000000000000000001", false, now.minus(Duration.ofDays(1)));
        withPlayers(fan, PLAYER + "가", PLAYER + "나");
        Cookie cookie = signedIn(admin);
        signedIn(fan);
        signedIn(fan);
        expire(signedIn(fan));
        anonymousSession();

        // when // then
        mockMvc.perform(get("/api/admin/members").cookie(cookie))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(2))
                .andExpect(jsonPath("$.totalPages").value(1))
                .andExpect(jsonPath("$.members[0].id").value(fan))
                .andExpect(jsonPath("$.members[0].provider").value("GOOGLE"))
                .andExpect(jsonPath("$.members[0].subjectHint").value("1170…"))
                .andExpect(jsonPath("$.members[0].role").value("USER"))
                .andExpect(jsonPath("$.members[0].playerCount").value(2))
                .andExpect(jsonPath("$.members[0].sessionCount").value(2))
                .andExpect(jsonPath("$.members[1].id").value(admin))
                .andExpect(jsonPath("$.members[1].role").value("ADMIN"))
                .andExpect(jsonPath("$.members[1].playerCount").value(0))
                .andExpect(jsonPath("$.members[1].sessionCount").value(1));
    }

    @Test
    @DisplayName("공급자나 역할을 주면 그 회원만 나온다")
    void filters() throws Exception {
        // given
        Instant now = Instant.now();
        long admin = account(Account.Provider.KAKAO, "admin", true, now);
        long google = account(Account.Provider.GOOGLE, "google-fan", false, now);
        account(Account.Provider.KAKAO, "kakao-fan", false, now);
        Cookie cookie = signedIn(admin);

        // when // then
        mockMvc.perform(get("/api/admin/members?provider=GOOGLE").cookie(cookie))
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.members[0].id").value(google));
        mockMvc.perform(get("/api/admin/members?role=ADMIN").cookie(cookie))
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.members[0].id").value(admin));
        mockMvc.perform(get("/api/admin/members?provider=NAVER").cookie(cookie)).andExpect(status().isBadRequest());
    }

    @ParameterizedTest(name = "회원 {0}명이면 {1}쪽이고 마지막 쪽에 {2}명")
    @CsvSource({"50, 1, 50", "51, 2, 1"})
    @DisplayName("한 쪽에 50명씩 나눈다")
    void pages(int members, int pages, int onLastPage) throws Exception {
        // given
        Instant now = Instant.now();
        long admin = account(Account.Provider.KAKAO, "admin", true, now.minus(Duration.ofDays(1)));
        IntStream.range(1, members).forEach(i -> account(Account.Provider.KAKAO, "fan-" + i, false, now));
        Cookie cookie = signedIn(admin);

        // when // then
        mockMvc.perform(get("/api/admin/members?page=" + (pages - 1)).cookie(cookie))
                .andExpect(jsonPath("$.total").value(members))
                .andExpect(jsonPath("$.totalPages").value(pages))
                .andExpect(jsonPath("$.page").value(pages - 1))
                .andExpect(jsonPath("$.members.length()").value(onLastPage));
    }

    @Test
    @DisplayName("한 명 보기에는 내 선수 이름이 화면 순서로, 로그인 세션이 최근에 쓴 순으로 나오고, 내 계정이면 self가 참이다")
    void showsOne() throws Exception {
        // given
        Instant now = Instant.now();
        long admin = account(Account.Provider.KAKAO, "admin", true, now);
        long fan = account(Account.Provider.KAKAO, "fan", false, now);
        withPlayers(fan, PLAYER + "나", PLAYER + "가");
        Cookie cookie = signedIn(admin);
        Instant twoDaysAgo = Instant.ofEpochMilli(now.minus(Duration.ofDays(2)).toEpochMilli());
        touch(signedIn(fan), twoDaysAgo);
        signedIn(fan);

        // when // then
        mockMvc.perform(get("/api/admin/members/" + fan).cookie(cookie))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.member.id").value(fan))
                .andExpect(jsonPath("$.players[0].name").value(PLAYER + "나"))
                .andExpect(jsonPath("$.players[1].name").value(PLAYER + "가"))
                .andExpect(jsonPath("$.sessions.length()").value(2))
                .andExpect(jsonPath("$.sessions[1].lastAccessAt").value(twoDaysAgo.toString()))
                .andExpect(jsonPath("$.self").value(false));
        mockMvc.perform(get("/api/admin/members/" + admin).cookie(cookie)).andExpect(jsonPath("$.self").value(true));
        mockMvc.perform(get("/api/admin/members/" + (fan + 1000)).cookie(cookie)).andExpect(status().isNotFound());
    }

    @Test
    @DisplayName("로그인을 끊으면 그 회원의 모든 기기가 로그아웃되고 다른 회원은 그대로이며, 작업 기록에 끊은 수가 남는다")
    void disconnects() throws Exception {
        // given
        Instant now = Instant.now();
        long admin = account(Account.Provider.KAKAO, "admin", true, now);
        long fan = account(Account.Provider.KAKAO, "fan", false, now);
        long other = account(Account.Provider.KAKAO, "other", false, now);
        Cookie cookie = signedIn(admin);
        Cookie phone = signedIn(fan);
        Cookie laptop = signedIn(fan);
        Cookie otherPhone = signedIn(other);

        // when
        mockMvc.perform(delete("/api/admin/members/" + fan + "/sessions").cookie(cookie)).andExpect(status().isNoContent());

        // then
        mockMvc.perform(get("/api/me").cookie(phone)).andExpect(status().isUnauthorized());
        mockMvc.perform(get("/api/me").cookie(laptop)).andExpect(status().isUnauthorized());
        mockMvc.perform(get("/api/me").cookie(otherPhone)).andExpect(status().isOk());
        assertThat(accounts.findById(fan)).isPresent();
        assertThat(audits.findAll()).extracting(AdminAudit::getStatus, AdminAudit::getDetail)
                .containsExactly(org.assertj.core.groups.Tuple.tuple(204, "회원 " + fan + " 로그인 2개 끊기"));
    }

    @Test
    @DisplayName("대리 탈퇴하면 계정·내 선수·세션이 지워지고 카카오 연결 끊기를 부르며, 작업 기록에 남는다")
    void withdraws() throws Exception {
        // given
        Instant now = Instant.now();
        long admin = account(Account.Provider.KAKAO, "admin", true, now);
        long fan = account(Account.Provider.KAKAO, "kakao-fan-1", false, now);
        withPlayers(fan, PLAYER + "가");
        Cookie cookie = signedIn(admin);
        Cookie phone = signedIn(fan);

        // when
        mockMvc.perform(delete("/api/admin/members/" + fan).cookie(cookie)).andExpect(status().isNoContent());

        // then
        assertThat(accounts.findById(fan)).isEmpty();
        assertThat(jdbc.queryForObject("select count(*) from account_player where account_id = ?", Integer.class, fan))
                .isZero();
        mockMvc.perform(get("/api/me").cookie(phone)).andExpect(status().isUnauthorized());
        assertThat(unlinks()).containsExactly(fan + " KAKAO kakao-fan-1");
        assertThat(audits.findAll()).extracting(AdminAudit::getStatus, AdminAudit::getDetail)
                .containsExactly(org.assertj.core.groups.Tuple.tuple(204, "회원 " + fan + "(카카오) 대리 탈퇴"));
    }

    @Test
    @DisplayName("자기 자신과 다른 관리자는 대리 탈퇴할 수 없고, 막힌 요청도 작업 기록에 남는다")
    void withdrawRefusals() throws Exception {
        // given
        Instant now = Instant.now();
        long admin = account(Account.Provider.KAKAO, "admin", true, now);
        long otherAdmin = account(Account.Provider.KAKAO, "admin-2", true, now);
        Cookie cookie = signedIn(admin);

        // when // then
        mockMvc.perform(delete("/api/admin/members/" + admin).cookie(cookie))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("self"));
        mockMvc.perform(delete("/api/admin/members/" + otherAdmin).cookie(cookie))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("admin-target"));
        mockMvc.perform(delete("/api/admin/members/" + (otherAdmin + 1000)).cookie(cookie))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error").value("not-found"));
        assertThat(accounts.findAllById(List.of(admin, otherAdmin))).hasSize(2);
        assertThat(unlinks()).isEmpty();
        assertThat(audits.findAll()).extracting(AdminAudit::getStatus, AdminAudit::getDetail).containsExactlyInAnyOrder(
                org.assertj.core.groups.Tuple.tuple(409, "회원 " + admin + " 대리 탈퇴"),
                org.assertj.core.groups.Tuple.tuple(409, "회원 " + otherAdmin + " 대리 탈퇴"),
                org.assertj.core.groups.Tuple.tuple(404, "회원 " + (otherAdmin + 1000) + " 대리 탈퇴"));
    }

    @Test
    @DisplayName("자기 자신의 로그인은 여기서 끊을 수 없다")
    void cannotDisconnectSelf() throws Exception {
        // given
        long admin = account(Account.Provider.KAKAO, "admin", true, Instant.now());
        Cookie cookie = signedIn(admin);

        // when // then
        mockMvc.perform(delete("/api/admin/members/" + admin + "/sessions").cookie(cookie))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("self"));
        mockMvc.perform(get("/api/me").cookie(cookie)).andExpect(status().isOk());
    }

    @Test
    @DisplayName("관리자로 지정하면 그 회원이 바로 관리자 주소에 들어오고, 해제하면 바로 막힌다")
    void grantsAndRevokes() throws Exception {
        // given
        Instant now = Instant.now();
        long admin = account(Account.Provider.KAKAO, "admin", true, now);
        long fan = account(Account.Provider.KAKAO, "fan", false, now);
        Cookie cookie = signedIn(admin);
        Cookie fanCookie = signedIn(fan);

        // when
        mockMvc.perform(role(fan, "ADMIN").cookie(cookie)).andExpect(status().isNoContent());

        // then
        mockMvc.perform(get("/api/admin/members").cookie(fanCookie)).andExpect(status().isOk());

        // when
        mockMvc.perform(role(fan, "USER").cookie(cookie)).andExpect(status().isNoContent());

        // then
        mockMvc.perform(get("/api/admin/members").cookie(fanCookie)).andExpect(status().isForbidden());
        assertThat(audits.findAll()).extracting(AdminAudit::getDetail)
                .containsExactlyInAnyOrder("회원 " + fan + " 관리자 지정", "회원 " + fan + " 관리자 해제");
    }

    @Test
    @DisplayName("관리자가 한 명뿐이어도 자기 자신은 해제할 수 없어 관리자가 늘 한 명은 남는다")
    void cannotRevokeSelf() throws Exception {
        // given
        long admin = account(Account.Provider.KAKAO, "admin", true, Instant.now());
        Cookie cookie = signedIn(admin);

        // when // then
        mockMvc.perform(role(admin, "USER").cookie(cookie))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("self"));
        assertThat(accounts.findById(admin)).get().extracting(Account::isAdmin).isEqualTo(true);
    }

    @Test
    @DisplayName("권한 검사를 지난 뒤 다른 관리자에게 해제된 사람의 역할 바꾸기는 막혀, 둘이 서로를 해제해도 한 명은 남는다")
    void demotedActorCannotChangeRoles() {
        // given
        Instant now = Instant.now();
        long first = account(Account.Provider.KAKAO, "admin-1", true, now);
        long second = account(Account.Provider.KAKAO, "admin-2", true, now);
        administration.changeRole(first, second, Account.Role.USER);

        // when // then
        assertThatThrownBy(() -> administration.changeRole(second, first, Account.Role.USER))
                .isInstanceOf(AdminMemberRejected.class)
                .hasMessage("not-admin");
        assertThat(accounts.findById(first)).get().extracting(Account::isAdmin).isEqualTo(true);
    }

    @Test
    @DisplayName("같은 회원에게 관리자 지정과 대리 탈퇴가 동시에 와도 관리자가 된 계정은 지워지지 않는다")
    void grantAndWithdrawAtOnce() throws Exception {
        // given
        Instant now = Instant.now();
        long admin = account(Account.Provider.KAKAO, "admin", true, now);
        Cookie cookie = signedIn(admin);
        List<String> outcomes = new ArrayList<>();

        // when: 한 번만으로는 겹치지 않을 수 있어 여러 번 보낸다
        for (int round = 0; round < ROUNDS; round++) {
            long fan = account(Account.Provider.KAKAO, "fan-" + round, false, now);
            List<Integer> statuses = atOnce(
                    () -> mockMvc.perform(role(fan, "ADMIN").cookie(cookie)).andReturn().getResponse().getStatus(),
                    () -> mockMvc.perform(delete("/api/admin/members/" + fan).cookie(cookie)).andReturn().getResponse().getStatus());
            outcomes.add(statuses + " " + accounts.findById(fan).map(a -> a.getRole().name()).orElse("지워짐"));
        }

        // then: 지정이 먼저면 탈퇴가 409로 막혀 관리자로 남고, 탈퇴가 먼저면 지정이 계정을 못 찾는다(404)
        assertThat(outcomes).allMatch(o -> o.equals("[204, 409] ADMIN") || o.equals("[404, 204] 지워짐"));
    }

    @Test
    @DisplayName("마지막 관리자는 스스로 탈퇴할 수 없고, 관리자가 둘이면 탈퇴할 수 있다")
    void lastAdminCannotWithdraw() throws Exception {
        // given
        Instant now = Instant.now();
        long admin = account(Account.Provider.KAKAO, "admin", true, now);
        Cookie cookie = signedIn(admin);

        // when // then
        mockMvc.perform(delete("/api/me").cookie(cookie))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("last-admin"));
        assertThat(accounts.findById(admin)).isPresent();
        mockMvc.perform(get("/api/me").cookie(cookie)).andExpect(status().isOk());
        assertThat(unlinks()).isEmpty();

        // given
        long second = account(Account.Provider.KAKAO, "admin-2", true, now);

        // when // then
        mockMvc.perform(delete("/api/me").cookie(cookie)).andExpect(status().isNoContent());
        assertThat(accounts.findAll()).extracting(Account::getId).containsExactly(second);
    }

    @Test
    @DisplayName("관리자 둘이 동시에 스스로 탈퇴해도 한 명은 남는다")
    void twoAdminsWithdrawAtOnce() throws Exception {
        // given
        Instant now = Instant.now();
        List<String> outcomes = new ArrayList<>();

        // when
        for (int round = 0; round < ROUNDS; round++) {
            Cookie first = signedIn(account(Account.Provider.KAKAO, "admin-a-" + round, true, now));
            Cookie second = signedIn(account(Account.Provider.KAKAO, "admin-b-" + round, true, now));
            List<Integer> statuses = atOnce(
                    () -> mockMvc.perform(delete("/api/me").cookie(first)).andReturn().getResponse().getStatus(),
                    () -> mockMvc.perform(delete("/api/me").cookie(second)).andReturn().getResponse().getStatus());
            outcomes.add(statuses.stream().sorted().toList() + " 남은 관리자 " + accounts.findAll().stream().filter(Account::isAdmin).count());
            accounts.deleteAll();
        }

        // then
        assertThat(outcomes).containsOnly("[204, 409] 남은 관리자 1");
    }

    @ParameterizedTest(name = "page={0}이면 {1}")
    @CsvSource({"10000, 200", "10001, 400", "999999999, 400"})
    @DisplayName("회원 목록 쪽 번호는 10000까지 받고 넘으면 400이다")
    void pageLimit(String page, int expected) throws Exception {
        // given
        Cookie cookie = signedIn(account(Account.Provider.KAKAO, "admin", true, Instant.now()));

        // when // then
        mockMvc.perform(get("/api/admin/members?page=" + page).cookie(cookie)).andExpect(status().is(expected));
    }

    @Test
    @DisplayName("역할이 없거나 목록에 없는 값이면 400이고 바뀌지 않는다")
    void badRole() throws Exception {
        // given
        Instant now = Instant.now();
        long admin = account(Account.Provider.KAKAO, "admin", true, now);
        long fan = account(Account.Provider.KAKAO, "fan", false, now);
        Cookie cookie = signedIn(admin);

        // when // then
        mockMvc.perform(put("/api/admin/members/" + fan + "/role").cookie(cookie)
                .contentType(MediaType.APPLICATION_JSON).content("{}")).andExpect(status().isBadRequest());
        mockMvc.perform(role(fan, "OWNER").cookie(cookie)).andExpect(status().isBadRequest());
        assertThat(accounts.findById(fan)).get().extracting(Account::isAdmin).isEqualTo(false);
    }

    @Test
    @DisplayName("목록과 한 명 보기 응답은 응답 명세(openapi.json)와 같은 모양이다")
    void matchesSpec() throws Exception {
        // given
        Instant now = Instant.now();
        long admin = account(Account.Provider.KAKAO, "admin", true, now);
        long fan = account(Account.Provider.GOOGLE, "google-fan", false, now);
        withPlayers(fan, PLAYER + "가");
        Cookie cookie = signedIn(admin);
        signedIn(fan);

        // when
        MockHttpServletResponse list = mockMvc.perform(get("/api/admin/members").cookie(cookie)).andReturn().getResponse();
        MockHttpServletResponse one = mockMvc.perform(get("/api/admin/members/" + fan).cookie(cookie)).andReturn().getResponse();

        // then
        ObjectMapper json = new ObjectMapper();
        JsonNode spec = json.readTree(Files.readString(OpenApiSpec.FILE));
        assertThat(OpenApiSpec.mismatches(spec, "/api/admin/members", "get", 200,
                json.readTree(list.getContentAsByteArray()))).isEmpty();
        assertThat(OpenApiSpec.mismatches(spec, "/api/admin/members/{id}", "get", 200,
                json.readTree(one.getContentAsByteArray()))).isEmpty();
    }

    @Test
    @DisplayName("관리자로 지정하면 그 회원이 90일로 로그인해 둔 세션이 모두 14일로 줄고, 다른 회원의 세션은 그대로다")
    void grantingShortensThatMembersSessions() throws Exception {
        // given
        Instant now = Instant.now();
        long admin = account(Account.Provider.KAKAO, "admin", true, now);
        long fan = account(Account.Provider.KAKAO, "fan", false, now);
        long other = account(Account.Provider.GOOGLE, "other", false, now);
        Cookie cookie = signedIn(admin);
        signedIn(fan);
        signedIn(fan);
        signedIn(other);

        // when
        mockMvc.perform(role(fan, "ADMIN").cookie(cookie)).andExpect(status().isNoContent());

        // then
        assertThat(idleDays(fan)).containsExactly(14, 14);
        assertThat(idleDays(other)).containsExactly(90);
    }

    @Test
    @DisplayName("관리자로 지정한 회원의 세션 가운데 14일 넘게 쉰 것은 바로 끝나고, 14일이 안 된 것은 남는다")
    void grantingEndsSessionsIdleForOverFourteenDays() throws Exception {
        // given
        Instant now = Instant.now();
        long admin = account(Account.Provider.KAKAO, "admin", true, now);
        long fan = account(Account.Provider.KAKAO, "fan", false, now);
        Cookie cookie = signedIn(admin);
        Cookie idleTooLong = signedIn(fan);
        Cookie idleWithin = signedIn(fan);
        touch(idleTooLong, now.minus(Duration.ofDays(14)).minus(Duration.ofHours(1)));
        touch(idleWithin, now.minus(Duration.ofDays(14)).plus(Duration.ofHours(1)));

        // when
        mockMvc.perform(role(fan, "ADMIN").cookie(cookie)).andExpect(status().isNoContent());

        // then
        mockMvc.perform(get("/api/admin/members").cookie(idleTooLong)).andExpect(status().isUnauthorized());
        mockMvc.perform(get("/api/admin/members").cookie(idleWithin)).andExpect(status().isOk());
    }

    @Test
    @DisplayName("배포 때 한 번 도는 정리(V37)는 관리자의 90일 세션만 14일로 줄이고, 그 가운데 14일 넘게 쉰 세션은 끝낸다")
    void theDeployCleanupShortensOnlyAdminSessions() throws Exception {
        // given
        Instant now = Instant.now();
        long admin = account(Account.Provider.KAKAO, "admin", true, now);
        long fan = account(Account.Provider.KAKAO, "fan", false, now);
        Cookie adminIdleTooLong = signedIn(admin);
        Cookie adminIdleWithin = signedIn(admin);
        Cookie fanIdle = signedIn(fan);
        anonymousSession();
        touch(adminIdleTooLong, now.minus(Duration.ofDays(14)).minus(Duration.ofHours(1)));
        touch(adminIdleWithin, now.minus(Duration.ofDays(14)).plus(Duration.ofHours(1)));
        touch(fanIdle, now.minus(Duration.ofDays(15)));

        // when
        new ResourceDatabasePopulator(new ClassPathResource("db/migration/V37__admin_session_fourteen_days.sql"))
                .execute(jdbc.getDataSource());

        // then
        assertThat(idleDays(admin)).containsExactly(14, 14);
        assertThat(idleDays(fan)).containsExactly(90);
        assertThat(jdbc.queryForObject("select count(*) from SPRING_SESSION where PRINCIPAL_NAME is null", Integer.class))
                .isEqualTo(1);
        mockMvc.perform(get("/api/admin/members").cookie(adminIdleTooLong)).andExpect(status().isUnauthorized());
        mockMvc.perform(get("/api/admin/members").cookie(adminIdleWithin)).andExpect(status().isOk());
        mockMvc.perform(get("/api/me").cookie(fanIdle)).andExpect(status().isOk());
    }

    /** 이 계정의 세션마다, 쓰지 않고 지나도 유지되는 날 수 */
    private List<Integer> idleDays(long accountId) {
        return jdbc.queryForList("select MAX_INACTIVE_INTERVAL / 86400 from SPRING_SESSION where PRINCIPAL_NAME = ?",
                Integer.class, Long.toString(accountId));
    }

    private org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder role(long accountId, String role) {
        return put("/api/admin/members/" + accountId + "/role")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"role\":\"" + role + "\"}");
    }

    private long account(Account.Provider provider, String subject, boolean admin, Instant createdAt) {
        Account account = new Account(provider, subject, createdAt);
        if (admin) {
            account.grantAdmin();
        }
        return accounts.save(account).getId();
    }

    private void withPlayers(long accountId, String... names) {
        List<Long> ids = new ArrayList<>();
        for (String name : names) {
            ids.add(players.save(new Player(name)).getId());
        }
        transactions.executeWithoutResult(status -> accounts.findById(accountId).orElseThrow().replacePlayers(ids));
    }

    /** 로그인이 끝난 뒤와 같은 세션을 만들고 그 쿠키를 준다(AdminAccessTest와 같은 값) */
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

    private void anonymousSession() {
        saveAnonymous(sessions);
    }

    private static <S extends Session> void saveAnonymous(SessionRepository<S> repository) {
        S session = repository.createSession();
        session.setAttribute("다녀오는중", "yes");
        repository.save(session);
    }

    /** 끝난 세션: 정리 작업이 아직 지우지 않아 줄은 남아 있다 */
    private void expire(Cookie cookie) {
        jdbc.update("update SPRING_SESSION set EXPIRY_TIME = ? where SESSION_ID = ?",
                Instant.now().minusSeconds(60).toEpochMilli(), sessionId(cookie));
    }

    private void touch(Cookie cookie, Instant lastAccess) {
        jdbc.update("update SPRING_SESSION set LAST_ACCESS_TIME = ? where SESSION_ID = ?", lastAccess.toEpochMilli(),
                sessionId(cookie));
    }

    private static String sessionId(Cookie cookie) {
        return new String(Base64.getDecoder().decode(cookie.getValue()), StandardCharsets.UTF_8);
    }

    /** 두 요청을 두 스레드에서 같은 순간에 출발시키고, 넘긴 순서대로 응답 코드를 준다 */
    private static List<Integer> atOnce(Callable<Integer> first, Callable<Integer> second) throws Exception {
        CyclicBarrier start = new CyclicBarrier(2);
        try (ExecutorService pool = Executors.newFixedThreadPool(2)) {
            Future<Integer> a = pool.submit(() -> { start.await(); return first.call(); });
            Future<Integer> b = pool.submit(() -> { start.await(); return second.call(); });
            return List.of(a.get(), b.get());
        }
    }

    private List<String> unlinks() {
        return ((RecordingUnlink) providerUnlink).calls;
    }

    /** 카카오를 부르지 않고 연결 끊기를 부른 기록만 남긴다 */
    static final class RecordingUnlink extends ProviderUnlink {

        final List<String> calls = new CopyOnWriteArrayList<>();

        RecordingUnlink() {
            super(null, "http://localhost:1");
        }

        @Override
        void unlink(long accountId, Account.Provider provider, String subject) {
            calls.add(accountId + " " + provider + " " + subject);
        }
    }
}
