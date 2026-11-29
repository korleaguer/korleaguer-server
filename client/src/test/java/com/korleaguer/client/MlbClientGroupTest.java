package com.korleaguer.client;

import com.korleaguer.domain.Role;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.assertj.core.api.Assertions.assertThat;

/** MLB에 물을 기록 묶음은 역할 하나로 고른다(수집 세 곳이 같은 함수를 쓴다) */
class MlbClientGroupTest {

    @ParameterizedTest(name = "{0}는 {1} 묶음을 묻는다")
    @DisplayName("투수는 투구 묶음, 타자는 타격 묶음을 MLB에 묻는다")
    @CsvSource({"PITCHER, PITCHING, pitching", "HITTER, HITTING, hitting"})
    void picksGroupByRole(Role role, MlbClient.Group expected, String apiValue) {
        // when
        MlbClient.Group group = MlbClient.Group.of(role);

        // then
        assertThat(group).isEqualTo(expected);
        assertThat(group.value()).isEqualTo(apiValue);
    }
}
