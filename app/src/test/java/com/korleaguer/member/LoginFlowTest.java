package com.korleaguer.member;

import com.korleaguer.domain.Account;
import com.korleaguer.domain.AccountRepository;
import com.korleaguer.support.CommittedDbTest;
import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.test.context.bean.override.convention.TestBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.web.util.UriComponentsBuilder;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Date;
import java.util.concurrent.Callable;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 카카오·구글 로그인 전체 흐름(이슈 #514). 공급자는 이 테스트가 띄운 가짜 서버(토큰 주소, 서명 키 주소)다.
 * 로그인 시작 → 공급자에서 돌아옴 → 계정 저장·세션 쿠키 → 로그인 상태 → 로그아웃·탈퇴(이슈 #522)를 실제 필터와 DB로 지난다.
 * 탈퇴 때 부르는 카카오 연결 끊기도 같은 가짜 서버가 받는다. 앱 로그인(이슈 #524)은 안쪽 묶음 {@link AppLogin}에 있다.
 * 계정이 실제로 저장되는지가 핵심이라 되돌리지 않는 DB를 쓴다(TESTING.md). 계정·세션 표는 샘플 줄이 없어 통째로 비운다.
 */
@CommittedDbTest
@AutoConfigureMockMvc
class LoginFlowTest {

    private static final FakeProvider PROVIDER = FakeProvider.start();
    private static final String SESSION_COOKIE = "kl_session";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private AccountRepository accounts;

    @Autowired
    private JdbcTemplate jdbc;

    /** 카카오·구글 설정은 운영과 같게 만들고, 공급자 주소만 가짜 서버로 바꾼다 */
    @TestBean
    private LoginClients loginClients;

    static LoginClients loginClients() {
        String redirect = "{baseUrl}/login/oauth2/code/{registrationId}";
        LoginProperties.Client kakaoKey = new LoginProperties.Client(FakeProvider.CLIENT_ID, FakeProvider.CLIENT_SECRET);
        return new LoginClients(List.of(
                PROVIDER.pointAt(LoginClients.kakao(kakaoKey, redirect)),
                PROVIDER.pointAt(LoginClients.google(kakaoKey, redirect))));
    }

    /** 카카오 연결 끊기도 가짜 서버로 보낸다 */
    @TestBean
    private ProviderUnlink providerUnlink;

    static ProviderUnlink providerUnlink() {
        return new ProviderUnlink(FakeProvider.ADMIN_KEY, PROVIDER.issuer());
    }

    @BeforeEach
    void clear() {
        accounts.deleteAll();
        jdbc.update("delete from SPRING_SESSION");
        PROVIDER.unlinkRequests.clear();
        PROVIDER.unlinkStatus = 200;
    }

    @Test
    @DisplayName("카카오로 처음 로그인하면 계정이 생기고 홈으로 돌아가며, 그 쿠키로 로그인 상태를 물으면 카카오라고 답한다")
    void firstLoginCreatesAccount() throws Exception {
        // when
        Cookie session = login("kakao", "kakao-user-1");

        // then
        mockMvc.perform(get("/api/me").cookie(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.provider").value("KAKAO"));
        assertThat(accounts.findAll())
                .extracting(Account::getProvider, Account::getProviderSubject)
                .containsExactly(org.assertj.core.groups.Tuple.tuple(Account.Provider.KAKAO, "kakao-user-1"));
        assertThat(PROVIDER.lastTokenRequest).contains("client_secret=" + FakeProvider.CLIENT_SECRET);
    }

    @Test
    @DisplayName("세션 쿠키는 자바스크립트가 읽지 못하고 https로만 가며, 다른 사이트에서 시작한 요청에는 붙지 않고, 90일 남는다")
    void sessionCookieFlags() throws Exception {
        // when
        MvcResult started = mockMvc.perform(get("/oauth2/authorization/kakao")).andReturn();

        // then
        assertThat(started.getResponse().getHeader("Set-Cookie"))
                .startsWith(SESSION_COOKIE + "=")
                .contains("Path=/", "Max-Age=7776000", "Secure", "HttpOnly", "SameSite=Lax");
    }

    @Test
    @DisplayName("같은 사람이 다시 로그인하면 계정을 새로 만들지 않고 같은 계정으로 들어온다")
    void secondLoginReusesAccount() throws Exception {
        // given
        login("kakao", "kakao-user-1");
        long firstId = accounts.findAll().getFirst().getId();

        // when
        login("kakao", "kakao-user-1");

        // then
        assertThat(accounts.findAll()).extracting(Account::getId).containsExactly(firstId);
    }

    @Test
    @DisplayName("카카오와 구글이 같은 회원번호를 줘도 서로 다른 계정이다")
    void providersDoNotShareAccounts() throws Exception {
        // when
        Cookie kakao = login("kakao", "same-number");
        Cookie google = login("google", "same-number");

        // then
        assertThat(accounts.findAll()).hasSize(2);
        mockMvc.perform(get("/api/me").cookie(google)).andExpect(jsonPath("$.provider").value("GOOGLE"));
        mockMvc.perform(get("/api/me").cookie(kakao)).andExpect(jsonPath("$.provider").value("KAKAO"));
    }

    @Test
    @DisplayName("로그인한 세션은 90일 동안 쓰지 않아야 끝나고, 공급자에 다녀오는 동안의 세션은 10분이면 끝난다")
    void sessionLifetimes() throws Exception {
        // given
        MvcResult started = mockMvc.perform(get("/oauth2/authorization/kakao")).andReturn();

        // when
        int beforeLogin = jdbc.queryForObject("select MAX_INACTIVE_INTERVAL from SPRING_SESSION", Integer.class);
        login("kakao", "kakao-user-1", started);
        int loggedIn = jdbc.queryForObject("select MAX_INACTIVE_INTERVAL from SPRING_SESSION", Integer.class);

        // then
        assertThat(beforeLogin).isEqualTo(10 * 60);
        assertThat(loggedIn).isEqualTo(90 * 24 * 60 * 60);
    }

    @Test
    @DisplayName("관리자 계정으로 로그인한 세션은 14일 동안 쓰지 않으면 끝난다")
    void anAdminSessionEndsAfterFourteenIdleDays() throws Exception {
        // given
        login("kakao", "kakao-admin-1");
        Account admin = accounts.findAll().getFirst();
        admin.grantAdmin();
        accounts.save(admin);
        jdbc.update("delete from SPRING_SESSION");

        // when
        login("kakao", "kakao-admin-1");

        // then
        assertThat(jdbc.queryForObject("select MAX_INACTIVE_INTERVAL from SPRING_SESSION", Integer.class))
                .isEqualTo(14 * 24 * 60 * 60);
    }

    @Test
    @DisplayName("로그인하면 세션 번호가 바뀌어, 로그인 전 쿠키로는 로그인 상태가 보이지 않는다")
    void loginChangesSessionId() throws Exception {
        // given
        MvcResult started = mockMvc.perform(get("/oauth2/authorization/kakao")).andReturn();
        Cookie beforeLogin = started.getResponse().getCookie(SESSION_COOKIE);

        // when
        Cookie afterLogin = login("kakao", "kakao-user-1", started);

        // then
        assertThat(afterLogin.getValue()).isNotEqualTo(beforeLogin.getValue());
        mockMvc.perform(get("/api/me").cookie(beforeLogin)).andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("로그아웃하면 세션이 지워져 같은 쿠키로 물어도 로그인하지 않은 것으로 답한다")
    void logout() throws Exception {
        // given
        Cookie session = login("kakao", "kakao-user-1");

        // when
        mockMvc.perform(post("/api/me/logout").cookie(session)).andExpect(status().isNoContent());

        // then
        mockMvc.perform(get("/api/me").cookie(session)).andExpect(status().isUnauthorized());
        assertThat(jdbc.queryForObject("select count(*) from SPRING_SESSION", Integer.class)).isZero();
        assertThat(accounts.count()).isOne();
    }

    @Test
    @DisplayName("카카오 계정으로 탈퇴하면 계정과 내 선수가 지워지고, 세션 쿠키도 지워지며, 어드민 키로 그 회원번호의 앱 연결을 끊는다")
    void withdrawKakao() throws Exception {
        // given
        Cookie session = login("kakao", "kakao-user-1");
        long playerId = jdbc.queryForObject("select min(id) from player", Long.class);
        mockMvc.perform(put("/api/me/players").cookie(session).contentType(MediaType.APPLICATION_JSON)
                .content("{\"playerIds\":[" + playerId + "]}")).andExpect(status().isOk());

        // when
        MvcResult withdrawn = mockMvc.perform(delete("/api/me").cookie(session)).andExpect(status().isNoContent()).andReturn();

        // then
        assertThat(withdrawn.getResponse().getHeader("Set-Cookie")).startsWith(SESSION_COOKIE + "=;").contains("Max-Age=0");
        mockMvc.perform(get("/api/me").cookie(session)).andExpect(status().isUnauthorized());
        assertThat(accounts.count()).isZero();
        assertThat(jdbc.queryForObject("select count(*) from account_player", Integer.class)).isZero();
        assertThat(PROVIDER.unlinkRequests)
                .containsExactly("KakaoAK " + FakeProvider.ADMIN_KEY + " | target_id_type=user_id&target_id=kakao-user-1");
    }

    @Test
    @DisplayName("탈퇴하면 같은 계정으로 로그인해 둔 다른 기기도 로그아웃된다")
    void withdrawLogsOutEveryDevice() throws Exception {
        // given
        Cookie phone = login("kakao", "kakao-user-1");
        Cookie pc = login("kakao", "kakao-user-1");

        // when
        mockMvc.perform(delete("/api/me").cookie(phone)).andExpect(status().isNoContent());

        // then
        mockMvc.perform(get("/api/me").cookie(pc)).andExpect(status().isUnauthorized());
        assertThat(jdbc.queryForObject("select count(*) from SPRING_SESSION", Integer.class)).isZero();
    }

    @Test
    @DisplayName("탈퇴를 거의 동시에 두 번 불러도 오류 없이 끝나고, 카카오 연결 끊기는 한 번만 나간다")
    void withdrawTwiceAtOnce() throws Exception {
        // given
        Cookie session = login("kakao", "kakao-user-1");
        Callable<Integer> withdraw = () -> mockMvc.perform(delete("/api/me").cookie(session)).andReturn().getResponse().getStatus();

        // when
        List<Integer> statuses;
        try (ExecutorService pool = Executors.newFixedThreadPool(2)) {
            statuses = pool.invokeAll(List.of(withdraw, withdraw)).stream().map(LoginFlowTest::result).toList();
        }

        // then: 늦은 요청이 앞 요청이 세션을 지운 뒤에 들어오면 이미 로그아웃돼 401이다. 어느 순서든 한쪽은 204다
        assertThat(statuses).contains(204).isSubsetOf(204, 401);
        assertThat(accounts.count()).isZero();
        assertThat(PROVIDER.unlinkRequests).hasSize(1);
    }

    private static <T> T result(Future<T> future) {
        try {
            return future.get();
        } catch (InterruptedException | ExecutionException e) {
            throw new IllegalStateException(e);
        }
    }

    @Test
    @DisplayName("다른 계정의 세션과 계정은 남는다")
    void withdrawKeepsOtherAccounts() throws Exception {
        // given
        Cookie leaving = login("kakao", "kakao-user-1");
        Cookie staying = login("kakao", "kakao-user-2");

        // when
        mockMvc.perform(delete("/api/me").cookie(leaving)).andExpect(status().isNoContent());

        // then
        mockMvc.perform(get("/api/me").cookie(staying)).andExpect(status().isOk());
        assertThat(accounts.findAll()).extracting(Account::getProviderSubject).containsExactly("kakao-user-2");
    }

    @Test
    @DisplayName("구글 계정으로 탈퇴하면 계정만 지우고 카카오 연결 끊기는 부르지 않는다")
    void withdrawGoogle() throws Exception {
        // given
        Cookie session = login("google", "google-user-1");

        // when
        mockMvc.perform(delete("/api/me").cookie(session)).andExpect(status().isNoContent());

        // then
        assertThat(accounts.count()).isZero();
        assertThat(PROVIDER.unlinkRequests).isEmpty();
    }

    @Test
    @DisplayName("카카오 연결 끊기가 실패해도 탈퇴는 끝난다")
    void withdrawWhenUnlinkFails() throws Exception {
        // given
        Cookie session = login("kakao", "kakao-user-1");
        PROVIDER.unlinkStatus = 500;

        // when
        mockMvc.perform(delete("/api/me").cookie(session)).andExpect(status().isNoContent());

        // then
        assertThat(accounts.count()).isZero();
        assertThat(PROVIDER.unlinkRequests).hasSize(1);
        mockMvc.perform(get("/api/me").cookie(session)).andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("로그인하지 않고 탈퇴를 부르면 401이다")
    void withdrawNeedsLogin() throws Exception {
        // when // then
        mockMvc.perform(delete("/api/me")).andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("공급자에서 돌아온 값이 로그인을 시작한 세션과 맞지 않으면 계정을 만들지 않고 실패 표시를 달아 홈으로 보낸다")
    void wrongStateFails() throws Exception {
        // given
        Cookie started = mockMvc.perform(get("/oauth2/authorization/kakao")).andReturn().getResponse().getCookie(SESSION_COOKIE);

        // when // then
        mockMvc.perform(get("/login/oauth2/code/kakao").param("code", "code").param("state", "not-ours").cookie(started))
                .andExpect(status().isFound())
                .andExpect(redirectedUrl("/?login=failed"));
        assertThat(accounts.count()).isZero();
        // 실패 예외를 세션에 넣지 않는다(DB 세션에 직렬화되면 원인 예외에 따라 500이 난다)
        assertThat(jdbc.queryForObject("select count(*) from SPRING_SESSION_ATTRIBUTES where ATTRIBUTE_NAME = ?",
                Integer.class, "SPRING_SECURITY_LAST_EXCEPTION")).isZero();
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {"nope", "KAKAO", "kakao2"})
    @DisplayName("등록하지 않은 공급자 이름으로 로그인을 시작하면 서버 오류가 아니라 없는 주소로 답하고 세션을 만들지 않는다")
    void unknownProviderIsNotFound(String provider) throws Exception {
        // when // then
        mockMvc.perform(get("/oauth2/authorization/" + provider).param("app", "1"))
                .andExpect(status().isNotFound())
                .andExpect(header().doesNotExist("Set-Cookie"));
        assertThat(jdbc.queryForObject("select count(*) from SPRING_SESSION", Integer.class)).isZero();
    }

    @Test
    @DisplayName("로그인하지 않은 사람이 화면 API를 부르면 세션을 만들지 않는다")
    void anonymousRequestsMakeNoSession() throws Exception {
        // when // then
        mockMvc.perform(get("/api/players")).andExpect(status().isOk()).andExpect(header().doesNotExist("Set-Cookie"));
        mockMvc.perform(get("/api/me")).andExpect(status().isUnauthorized()).andExpect(header().doesNotExist("Set-Cookie"));
        assertThat(jdbc.queryForObject("select count(*) from SPRING_SESSION", Integer.class)).isZero();
    }

    /**
     * 앱 로그인(이슈 #524). 앱은 시스템 로그인 창에서 {@code ?app=1}로 로그인을 시작하고, 끝나면 앱 주소로 받은 코드를
     * 웹뷰가 웹 서버를 거쳐 세션으로 바꾼다.
     */
    @Nested
    class AppLogin {

        /** 앱이 만드는 비밀 값(PKCE verifier)과 그 SHA-256 base64url(challenge). challenge는 파이썬 hashlib로 따로 계산한 값이다 */
        private static final String VERIFIER = "dBjftJeZ4CVP-mJ92K1qUdQJ2HR3QqbzKkGfC7ExPXk";
        private static final String CHALLENGE = "6MwJAUe-lHyHcSQAYoT85L6hnhQzz8hR1uYWbsXncJc";

        @Test
        @DisplayName("PKCE challenge는 verifier의 SHA-256을 채움 없는 base64url로 쓴 값이다")
        void challengeOfVerifier() {
            // when // then
            assertThat(AppLoginCodes.challengeOf(VERIFIER)).isEqualTo(CHALLENGE);
        }

        @Test
        @DisplayName("verifier가 틀리면 코드를 바꿀 수 없고, 코드는 남아 맞는 verifier로는 바꿀 수 있다")
        void wrongVerifier() throws Exception {
            // given
            String code = appCode(appLogin("kakao", "kakao-user-1"));

            // when // then
            redeem(code, "x".repeat(43)).andExpect(status().isBadRequest());
            redeem(code, VERIFIER).andExpect(status().isNoContent());
        }

        @Test
        @DisplayName("challenge 없이 시작한 앱 로그인은 코드를 만들지 않고 실패로 앱에 돌려보낸다")
        void appLoginNeedsChallenge() throws Exception {
            // given
            MvcResult started = mockMvc.perform(get("/oauth2/authorization/kakao").param("app", "1")).andReturn();

            // when
            MvcResult back = finishAtProvider("kakao", "kakao-user-1", started);

            // then
            assertThat(back.getResponse().getRedirectedUrl()).isEqualTo("korleaguer://auth?error=login_failed");
            assertThat(jdbc.queryForObject("select count(*) from app_login_code", Integer.class)).isZero();
        }

        @Test
        @DisplayName("verifier가 없거나 모양이 틀리면 400이다")
        void verifierShape() throws Exception {
            // given
            String code = appCode(appLogin("kakao", "kakao-user-1"));

            // when // then
            mockMvc.perform(post("/api/login/app-code").contentType(MediaType.APPLICATION_JSON)
                    .content("{\"code\":\"" + code + "\"}")).andExpect(status().isBadRequest());
            redeem(code, "short").andExpect(status().isBadRequest());
        }

        @Test
        @DisplayName("앱이 시작한 로그인은 홈 대신 앱 주소로 코드를 보내고, 시스템 로그인 창에는 로그인 세션을 남기지 않는다")
        void sendsCodeToApp() throws Exception {
            // when
            MvcResult back = appLogin("kakao", "kakao-user-1");

            // then
            String code = appCode(back);
            assertThat(code).hasSize(43).matches("[A-Za-z0-9_-]+");
            assertThat(loggedInSessions()).isZero();
            assertThat(jdbc.queryForObject("select MAX_INACTIVE_INTERVAL from SPRING_SESSION", Integer.class)).isEqualTo(10 * 60);
            // DB에는 코드가 아니라 해시만 있다
            assertThat(jdbc.queryForList("select code_hash from app_login_code", String.class))
                    .singleElement().asString().hasSize(64).isNotEqualTo(code);
        }

        @Test
        @DisplayName("코드를 바꾸면 90일 로그인 세션 쿠키를 받고, 그 쿠키로 로그인 상태를 물으면 그 계정이라고 답한다")
        void codeBecomesSession() throws Exception {
            // given
            String code = appCode(appLogin("google", "google-user-1"));

            // when
            Cookie session = redeem(code).andExpect(status().isNoContent()).andReturn().getResponse().getCookie(SESSION_COOKIE);

            // then
            mockMvc.perform(get("/api/me").cookie(session))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.provider").value("GOOGLE"));
            assertThat(jdbc.queryForObject("select MAX_INACTIVE_INTERVAL from SPRING_SESSION where PRINCIPAL_NAME is not null",
                    Integer.class)).isEqualTo(90 * 24 * 60 * 60);
            assertThat(jdbc.queryForObject("select count(*) from app_login_code", Integer.class)).isZero();
        }

        @Test
        @DisplayName("같은 코드는 한 번만 바꿀 수 있다")
        void codeWorksOnce() throws Exception {
            // given
            String code = appCode(appLogin("kakao", "kakao-user-1"));
            redeem(code).andExpect(status().isNoContent());

            // when // then
            redeem(code).andExpect(status().isBadRequest()).andExpect(header().doesNotExist("Set-Cookie"));
        }

        @Test
        @DisplayName("같은 코드를 거의 동시에 두 번 바꾸면 한쪽만 로그인한다")
        void codeRedeemedTwiceAtOnce() throws Exception {
            // given
            String code = appCode(appLogin("kakao", "kakao-user-1"));
            Callable<Integer> redeem = () -> redeem(code).andReturn().getResponse().getStatus();

            // when
            List<Integer> statuses;
            try (ExecutorService pool = Executors.newFixedThreadPool(2)) {
                statuses = pool.invokeAll(List.of(redeem, redeem)).stream().map(LoginFlowTest::result).toList();
            }

            // then
            assertThat(statuses).containsExactlyInAnyOrder(204, 400);
            assertThat(loggedInSessions()).isOne();
        }

        @Test
        @DisplayName("60초가 지난 코드는 바꿀 수 없고 지워진다")
        void expiredCode() throws Exception {
            // given
            String code = appCode(appLogin("kakao", "kakao-user-1"));
            jdbc.update("update app_login_code set expires_at = ?", Timestamp.from(Instant.parse("2000-01-01T00:00:00Z")));

            // when // then
            redeem(code).andExpect(status().isBadRequest());
            assertThat(jdbc.queryForObject("select count(*) from app_login_code", Integer.class)).isZero();
            assertThat(loggedInSessions()).isZero();
        }

        @Test
        @DisplayName("없는 코드나 빈 코드는 400이다")
        void wrongCode() throws Exception {
            // when // then
            redeem("no-such-code").andExpect(status().isBadRequest()).andExpect(jsonPath("$.error").exists());
            mockMvc.perform(post("/api/login/app-code").contentType(MediaType.APPLICATION_JSON).content("{}"))
                    .andExpect(status().isBadRequest());
        }

        @Test
        @DisplayName("웹뷰가 다른 계정으로 로그인해 있었으면 그 세션을 지우고 코드의 계정으로 새 세션을 만든다")
        void codeReplacesExistingSession() throws Exception {
            // given
            Cookie before = login("kakao", "kakao-user-1");
            String code = appCode(appLogin("kakao", "kakao-user-2"));

            // when
            Cookie after = mockMvc.perform(post("/api/login/app-code").cookie(before)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"code\":\"" + code + "\",\"verifier\":\"" + VERIFIER + "\"}"))
                    .andExpect(status().isNoContent())
                    .andReturn().getResponse().getCookie(SESSION_COOKIE);

            // then
            assertThat(after.getValue()).isNotEqualTo(before.getValue());
            mockMvc.perform(get("/api/me").cookie(before)).andExpect(status().isUnauthorized());
            long second = accounts.findByProviderAndProviderSubject(Account.Provider.KAKAO, "kakao-user-2").orElseThrow().getId();
            assertThat(jdbc.queryForList("select PRINCIPAL_NAME from SPRING_SESSION where PRINCIPAL_NAME is not null", String.class))
                    .containsExactly(Long.toString(second));
        }

        @Test
        @DisplayName("같은 브라우저에서 앱 로그인을 하다 말고 웹 로그인을 하면 웹 로그인처럼 홈으로 돌아간다")
        void webLoginAfterAbandonedAppLogin() throws Exception {
            // given
            Cookie browser = mockMvc.perform(get("/oauth2/authorization/kakao").param("app", "1"))
                    .andReturn().getResponse().getCookie(SESSION_COOKIE);

            // when
            MvcResult webStarted = mockMvc.perform(get("/oauth2/authorization/kakao").cookie(browser)).andReturn();
            MvcResult back = finishAtProvider("kakao", "kakao-user-1", webStarted, browser);

            // then
            assertThat(back.getResponse().getRedirectedUrl()).isEqualTo("/");
            assertThat(jdbc.queryForObject("select count(*) from app_login_code", Integer.class)).isZero();
        }

        @Test
        @DisplayName("앱이 시작한 로그인이 실패하면 앱 주소로 실패를 알려 시스템 로그인 창이 닫히게 한다")
        void failureGoesBackToApp() throws Exception {
            // given
            Cookie started = mockMvc.perform(get("/oauth2/authorization/kakao").param("app", "1"))
                    .andReturn().getResponse().getCookie(SESSION_COOKIE);

            // when // then
            mockMvc.perform(get("/login/oauth2/code/kakao").param("code", "code").param("state", "not-ours").cookie(started))
                    .andExpect(status().isFound())
                    .andExpect(redirectedUrl("korleaguer://auth?error=login_failed"));
        }

        @Test
        @DisplayName("탈퇴하면 아직 바꾸지 않은 앱 로그인 코드도 지워진다")
        void withdrawDeletesCodes() throws Exception {
            // given
            Cookie session = login("kakao", "kakao-user-1");
            String code = appCode(appLogin("kakao", "kakao-user-1"));

            // when
            mockMvc.perform(delete("/api/me").cookie(session)).andExpect(status().isNoContent());

            // then
            assertThat(jdbc.queryForObject("select count(*) from app_login_code", Integer.class)).isZero();
            redeem(code).andExpect(status().isBadRequest());
        }

        private MvcResult appLogin(String provider, String subject) throws Exception {
            return finishAtProvider(provider, subject, mockMvc.perform(get("/oauth2/authorization/" + provider)
                    .param("app", "1").param("challenge", CHALLENGE)).andReturn());
        }

        private String appCode(MvcResult back) {
            String url = back.getResponse().getRedirectedUrl();
            assertThat(url).startsWith("korleaguer://auth?code=");
            return query(url).get("code");
        }

        private int loggedInSessions() {
            return jdbc.queryForObject("select count(*) from SPRING_SESSION where PRINCIPAL_NAME is not null", Integer.class);
        }

        private ResultActions redeem(String code) throws Exception {
            return redeem(code, VERIFIER);
        }

        private ResultActions redeem(String code, String verifier) throws Exception {
            return mockMvc.perform(post("/api/login/app-code").contentType(MediaType.APPLICATION_JSON)
                    .content("{\"code\":\"" + code + "\",\"verifier\":\"" + verifier + "\"}"));
        }
    }

    private Cookie login(String provider, String subject) throws Exception {
        return login(provider, subject, mockMvc.perform(get("/oauth2/authorization/" + provider)).andReturn());
    }

    /** 공급자로 보낸 요청(started)의 state·nonce로 공급자가 로그인을 마치고 돌려보낸 것처럼 부른다. 로그인한 세션 쿠키를 돌려준다 */
    private Cookie login(String provider, String subject, MvcResult started) throws Exception {
        MvcResult back = finishAtProvider(provider, subject, started);
        assertThat(back.getResponse().getRedirectedUrl()).isEqualTo("/");
        return back.getResponse().getCookie(SESSION_COOKIE);
    }

    /** 공급자에서 로그인을 마치고 돌아온 응답(302)을 그대로 돌려준다 */
    private MvcResult finishAtProvider(String provider, String subject, MvcResult started) throws Exception {
        return finishAtProvider(provider, subject, started, started.getResponse().getCookie(SESSION_COOKIE));
    }

    /** 브라우저가 이미 세션 쿠키를 갖고 시작했으면(시작 응답에 쿠키가 다시 오지 않는다) 그 쿠키(browser)로 돌아온다 */
    private MvcResult finishAtProvider(String provider, String subject, MvcResult started, Cookie browser) throws Exception {
        assertThat(started.getResponse().getStatus()).isEqualTo(302);
        Map<String, String> query = query(started.getResponse().getRedirectedUrl());
        PROVIDER.nextLogin(subject, query.get("nonce"));

        return mockMvc.perform(get("/login/oauth2/code/" + provider)
                        .param("code", "code-from-provider")
                        .param("state", query.get("state"))
                        .cookie(browser))
                .andExpect(status().isFound())
                .andReturn();
    }

    /** 주소의 값은 인코딩된 채(state 끝의 = 가 %3D)라 풀어서 쓴다 */
    private static Map<String, String> query(String url) {
        return UriComponentsBuilder.fromUriString(url).build().getQueryParams().toSingleValueMap().entrySet().stream()
                .collect(Collectors.toMap(Map.Entry::getKey, e -> URLDecoder.decode(e.getValue(), StandardCharsets.UTF_8)));
    }

    /**
     * 가짜 OpenID Connect 공급자. 토큰 주소는 다음 로그인으로 정해 둔 회원번호·nonce가 든 ID 토큰을 서명해 주고,
     * 키 주소는 그 서명을 검사할 공개 키를 준다. 받은 토큰 요청 몸통을 남겨 비밀 값을 몸통으로 보냈는지 본다.
     */
    static final class FakeProvider {

        static final String CLIENT_ID = "test-client";
        static final String CLIENT_SECRET = "test-secret";
        static final String ADMIN_KEY = "test-admin-key";

        private final HttpServer server;
        private final RSAKey key;
        private volatile String subject;
        private volatile String nonce;
        volatile String lastTokenRequest = "";
        /** 받은 카카오 연결 끊기 요청("Authorization 머리글 | 몸통")과 그 답의 상태 코드 */
        final List<String> unlinkRequests = new CopyOnWriteArrayList<>();
        volatile int unlinkStatus = 200;

        private FakeProvider(HttpServer server, RSAKey key) {
            this.server = server;
            this.key = key;
        }

        static FakeProvider start() {
            try {
                HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
                FakeProvider provider = new FakeProvider(server, new RSAKeyGenerator(2048).keyID("test-key").generate());
                server.createContext("/token", provider::token);
                server.createContext("/v1/user/unlink", provider::unlink);
                server.createContext("/jwks", exchange -> reply(exchange, new JWKSet(provider.key.toPublicJWK()).toString()));
                server.start();
                return provider;
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            } catch (JOSEException e) {
                throw new IllegalStateException(e);
            }
        }

        String issuer() {
            return "http://127.0.0.1:" + server.getAddress().getPort();
        }

        /** 운영 설정에서 공급자 주소만 이 서버로 바꾼다 */
        ClientRegistration pointAt(ClientRegistration registration) {
            return ClientRegistration.withClientRegistration(registration)
                    .tokenUri(issuer() + "/token")
                    .jwkSetUri(issuer() + "/jwks")
                    .issuerUri(issuer())
                    .build();
        }

        void nextLogin(String subject, String nonce) {
            this.subject = subject;
            this.nonce = nonce;
        }

        private void token(HttpExchange exchange) throws IOException {
            lastTokenRequest = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            Instant now = Instant.now();
            try {
                SignedJWT idToken = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.RS256).keyID(key.getKeyID()).build(),
                        new JWTClaimsSet.Builder()
                                .issuer(issuer())
                                .subject(subject)
                                .audience(CLIENT_ID)
                                .issueTime(Date.from(now))
                                .expirationTime(Date.from(now.plusSeconds(300)))
                                .claim("nonce", nonce)
                                .build());
                idToken.sign(new RSASSASigner(key));
                reply(exchange, """
                        {"access_token":"access","token_type":"Bearer","expires_in":300,"scope":"openid","id_token":"%s"}"""
                        .formatted(idToken.serialize()));
            } catch (JOSEException e) {
                throw new IllegalStateException(e);
            }
        }

        private void unlink(HttpExchange exchange) throws IOException {
            unlinkRequests.add(exchange.getRequestHeaders().getFirst("Authorization") + " | "
                    + new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            if (unlinkStatus != 200) {
                exchange.sendResponseHeaders(unlinkStatus, -1);
                exchange.close();
                return;
            }
            reply(exchange, "{\"id\":1}");
        }

        private static void reply(HttpExchange exchange, String json) throws IOException {
            byte[] body = json.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        }
    }
}
