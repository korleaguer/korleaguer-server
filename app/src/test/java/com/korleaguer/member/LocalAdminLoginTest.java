package com.korleaguer.member;

import com.korleaguer.domain.Account;
import com.korleaguer.domain.AccountRepository;
import com.korleaguer.support.CommittedDbTest;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 로컬 개발용 관리자 로그인(이슈 #526). local 프로필 설정처럼 korleaguer.login.local-admin=true로 띄운다.
 * 켜지지 않은 운영·테스트에서 이 주소가 없는 것은 AdminAccessTest가 본다.
 * 뜰 때 계정을 만들고 세션을 저장하므로 되돌리지 않는 DB를 쓰고, 계정·세션 표(샘플 줄 없음)를 끝나면 비운다.
 */
@CommittedDbTest
@AutoConfigureMockMvc
@TestPropertySource(properties = "korleaguer.login.local-admin=true")
class LocalAdminLoginTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private AccountRepository accounts;

    @Autowired
    private JdbcTemplate jdbc;

    @AfterEach
    void clear() {
        accounts.deleteAll();
        jdbc.update("delete from SPRING_SESSION");
    }

    @Test
    @DisplayName("이 컴퓨터에서 부르면 관리자로 로그인한 세션을 받고 로컬 웹의 관리자 화면으로 간다")
    void signsInFromLoopback() throws Exception {
        // when
        MockHttpServletResponse response = mockMvc.perform(get("/dev/login/admin"))
                .andExpect(status().isFound())
                .andReturn().getResponse();

        // then
        assertThat(response.getRedirectedUrl()).isEqualTo("http://localhost:3000/admin");
        Cookie session = sessionCookie(response);
        mockMvc.perform(get("/api/admin/dashboard").cookie(session)).andExpect(status().isOk());
        assertThat(accounts.findByProviderAndProviderSubject(Account.Provider.KAKAO, LocalAdminLogin.SUBJECT))
                .hasValueSatisfying(account -> assertThat(account.isAdmin()).isTrue());
    }

    @Test
    @DisplayName("켜져 있어도 다른 컴퓨터에서 부르면 404이고 세션을 주지 않는다")
    void refusesOtherHosts() throws Exception {
        // when
        MockHttpServletResponse response = mockMvc.perform(get("/dev/login/admin").with(request -> {
                    request.setRemoteAddr("192.168.0.5");
                    return request;
                }))
                .andExpect(status().isNotFound())
                .andReturn().getResponse();

        // then
        assertThat(response.getHeaders(HttpHeaders.SET_COOKIE)).noneMatch(cookie -> cookie.startsWith("kl_session="));
    }

    /** Spring Session이 Set-Cookie 머리글로 준 세션 쿠키 */
    private static Cookie sessionCookie(MockHttpServletResponse response) {
        String header = response.getHeaders(HttpHeaders.SET_COOKIE).stream()
                .filter(cookie -> cookie.startsWith("kl_session="))
                .findFirst()
                .orElseThrow(() -> new AssertionError("세션 쿠키가 없다"));
        return new Cookie("kl_session", header.substring("kl_session=".length(), header.indexOf(';')));
    }
}
