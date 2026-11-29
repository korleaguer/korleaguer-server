package com.korleaguer.config;

import com.korleaguer.domain.Role;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.assertj.core.api.Assertions.assertThat;

/** 명단 밖 선수 설정(korean-mlb.yml)의 role 글자 → 역할. 수집과 기록 화면이 같은 값으로 묶음을 고른다 */
class KoreanMlbPropertiesTest {

    @ParameterizedTest(name = "role {0} → {1}")
    @DisplayName("role이 pitcher면 투수, 그 밖의 글자나 빈 값이면 타자 기록으로 넣는다")
    @CsvSource(value = {"pitcher, PITCHER", "Pitcher, PITCHER", "hitter, HITTER", "batter, HITTER", "NULL, HITTER"},
            nullValues = "NULL")
    void readsRoleText(String role, Role expected) {
        // given
        KoreanMlbProperties.Entry entry = new KoreanMlbProperties.Entry("박찬호", 61224L, role);

        // when // then
        assertThat(entry.asRole()).isEqualTo(expected);
    }
}
