package com.korleaguer.member;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.assertj.core.api.Assertions.assertThat;

/** 관리자 회원 목록에 보이는 공급자 회원번호 가리기(이슈 #528) */
class SubjectHintTest {

    @ParameterizedTest(name = "회원번호 {0} → {1}")
    @CsvSource({"12345, 1234…", "1234, 1…", "7, 7…"})
    @DisplayName("다섯 글자부터는 앞 네 글자를, 네 글자까지는 첫 글자만 보인다")
    void hint(String subject, String shown) {
        // when // then
        assertThat(MemberAdministration.hint(subject)).isEqualTo(shown);
    }
}
