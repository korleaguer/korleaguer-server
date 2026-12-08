package com.korleaguer.member;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 공급자 키를 넣지 않은 서버(키를 받기 전 운영, 로컬, 테스트, 이슈 #514). 로그인 주소는 없고, 로그인 상태는 늘 '로그인 안 함'이며,
 * 관리용 주소는 지금처럼 관리 토큰이 막는다.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class LoginOffTest {

    @Autowired
    private MockMvc mockMvc;

    @Test
    @DisplayName("키가 없으면 카카오 로그인을 시작해도 공급자로 보내지 않고 없는 주소로 답한다")
    void noLoginWithoutKeys() throws Exception {
        // when // then
        mockMvc.perform(get("/oauth2/authorization/kakao"))
                .andExpect(status().isNotFound())
                .andExpect(header().doesNotExist("Set-Cookie"));
    }

    @Test
    @DisplayName("키가 없어도 로그인 상태를 물으면 401, 로그아웃은 204로 답한다")
    void meAndLogoutStillAnswer() throws Exception {
        // when // then
        mockMvc.perform(get("/api/me")).andExpect(status().isUnauthorized());
        mockMvc.perform(post("/api/me/logout")).andExpect(status().isNoContent());
    }

    @Test
    @DisplayName("로그인 기능이 들어와도 관리용 수집 주소는 관리 토큰 없이 부르면 막힌다")
    void adminStillNeedsToken() throws Exception {
        // when // then
        mockMvc.perform(post("/admin/ingest/catch-up")).andExpect(status().isForbidden());
    }
}
