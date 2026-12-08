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
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.test.context.bean.override.convention.TestBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.web.util.UriComponentsBuilder;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 카카오·구글 로그인 전체 흐름(이슈 #514). 공급자는 이 테스트가 띄운 가짜 서버(토큰 주소, 서명 키 주소)다.
 * 로그인 시작 → 공급자에서 돌아옴 → 계정 저장·세션 쿠키 → 로그인 상태 → 로그아웃을 실제 필터와 DB로 지난다.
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

    @BeforeEach
    void clear() {
        accounts.deleteAll();
        jdbc.update("delete from SPRING_SESSION");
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

    @Test
    @DisplayName("로그인하지 않은 사람이 화면 API를 부르면 세션을 만들지 않는다")
    void anonymousRequestsMakeNoSession() throws Exception {
        // when // then
        mockMvc.perform(get("/api/players")).andExpect(status().isOk()).andExpect(header().doesNotExist("Set-Cookie"));
        mockMvc.perform(get("/api/me")).andExpect(status().isUnauthorized()).andExpect(header().doesNotExist("Set-Cookie"));
        assertThat(jdbc.queryForObject("select count(*) from SPRING_SESSION", Integer.class)).isZero();
    }

    private Cookie login(String provider, String subject) throws Exception {
        return login(provider, subject, mockMvc.perform(get("/oauth2/authorization/" + provider)).andReturn());
    }

    /** 공급자로 보낸 요청(started)의 state·nonce로 공급자가 로그인을 마치고 돌려보낸 것처럼 부른다. 로그인한 세션 쿠키를 돌려준다 */
    private Cookie login(String provider, String subject, MvcResult started) throws Exception {
        assertThat(started.getResponse().getStatus()).isEqualTo(302);
        // 주소의 값은 인코딩된 채(state 끝의 = 가 %3D)라 풀어서 쓴다
        Map<String, String> query = UriComponentsBuilder.fromUriString(started.getResponse().getRedirectedUrl())
                .build().getQueryParams().toSingleValueMap().entrySet().stream()
                .collect(Collectors.toMap(Map.Entry::getKey, e -> URLDecoder.decode(e.getValue(), StandardCharsets.UTF_8)));
        PROVIDER.nextLogin(subject, query.get("nonce"));

        MvcResult back = mockMvc.perform(get("/login/oauth2/code/" + provider)
                        .param("code", "code-from-provider")
                        .param("state", query.get("state"))
                        .cookie(started.getResponse().getCookie(SESSION_COOKIE)))
                .andExpect(status().isFound())
                .andExpect(redirectedUrl("/"))
                .andReturn();
        return back.getResponse().getCookie(SESSION_COOKIE);
    }

    /**
     * 가짜 OpenID Connect 공급자. 토큰 주소는 다음 로그인으로 정해 둔 회원번호·nonce가 든 ID 토큰을 서명해 주고,
     * 키 주소는 그 서명을 검사할 공개 키를 준다. 받은 토큰 요청 몸통을 남겨 비밀 값을 몸통으로 보냈는지 본다.
     */
    static final class FakeProvider {

        static final String CLIENT_ID = "test-client";
        static final String CLIENT_SECRET = "test-secret";

        private final HttpServer server;
        private final RSAKey key;
        private volatile String subject;
        private volatile String nonce;
        volatile String lastTokenRequest = "";

        private FakeProvider(HttpServer server, RSAKey key) {
            this.server = server;
            this.key = key;
        }

        static FakeProvider start() {
            try {
                HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
                FakeProvider provider = new FakeProvider(server, new RSAKeyGenerator(2048).keyID("test-key").generate());
                server.createContext("/token", provider::token);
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

        private static void reply(HttpExchange exchange, String json) throws IOException {
            byte[] body = json.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        }
    }
}
