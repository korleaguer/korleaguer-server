package com.korleaguer.api;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * GET /actuator/info: 운영 API가 지금 어느 커밋인지 서버 안에서 묻는 곳(#476).
 * 커밋은 Gradle이 실행 파일에 넣는다(app/build.gradle의 buildInfo). GitHub Actions에서는 GITHUB_SHA, 로컬은 local이다.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class ActuatorInfoTest {

    @Autowired
    private MockMvc mockMvc;

    @Test
    @DisplayName("지금 도는 앱에 물으면 빌드한 커밋을 답한다")
    void infoShowsBuiltCommit() throws Exception {
        // given
        String sha = System.getenv("GITHUB_SHA");
        String expected = sha == null || sha.isBlank() ? "local" : sha;

        // when // then
        mockMvc.perform(get("/actuator/info"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.build.commit").value(expected))
                .andExpect(jsonPath("$.build.artifact").value("korleaguer-server"));
    }
}
