package com.korleaguer.support;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.util.Arrays;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** MLB 경기 상태 → 저장하는 소문자 글자, 저장된 글자 → enum */
class GameStatusTest {

    @ParameterizedTest(name = "{0}·{1}·{2} → {3}")
    @DisplayName("MLB 경기 상태를 웹이 쓰는 값으로 바꾸고, 처음 보는 상태는 그 이름을 쓴다")
    @CsvSource(delimiter = '|', nullValues = "NULL", textBlock = """
            Final   | F    | Final                | final
            Final   | O    | Game Over            | final
            Final   | F    | Completed Early      | final
            Final   | D    | Postponed            | postponed
            Final   | C    | Cancelled            | canceled
            Live    | I    | In Progress          | in_progress
            Live    | M    | Manager challenge    | in_progress
            Live    | I    | Warmup               | scheduled
            Live    | I    | Delayed: Rain        | delayed
            Live    | U    | Suspended: Rain      | suspended
            Preview | S    | Scheduled            | scheduled
            Preview | P    | Pre-Game             | scheduled
            Preview | P    | Delayed Start: Rain  | delayed
            NULL    | F    | NULL                 | final
            NULL    | NULL | Something New        | something_new
            NULL    | NULL | NULL                 | unknown
            """)
    void mapsMlbStatus(String abstractState, String codedState, String detailedState, String expected) {
        // when // then
        assertThat(GameStatus.fromMlb(abstractState, codedState, detailedState)).isEqualTo(expected);
    }

    @ParameterizedTest(name = "{0} → {1}")
    @DisplayName("저장된 글자를 enum으로 읽고, 표에 없는 글자는 OTHER, 없으면 UNKNOWN이다")
    @CsvSource(delimiter = '|', nullValues = "NULL", textBlock = """
            scheduled     | SCHEDULED
            in_progress   | IN_PROGRESS
            final         | FINAL
            postponed     | POSTPONED
            canceled      | CANCELED
            delayed       | DELAYED
            suspended     | SUSPENDED
            abandoned     | ABANDONED
            unknown       | UNKNOWN
            NULL          | UNKNOWN
            something_new | OTHER
            Final         | OTHER
            """)
    void readsStoredValue(String stored, GameStatus expected) {
        // when // then
        assertThat(GameStatus.of(stored)).isEqualTo(expected);
    }

    @Test
    @DisplayName("정해진 글자가 있는 상태는 읽고 쓰면 그대로이고, OTHER는 글자가 없다")
    void valuesRoundTrip() {
        // when // then
        for (GameStatus status : GameStatus.values()) {
            if (status == GameStatus.OTHER) {
                assertThatThrownBy(status::value).isInstanceOf(IllegalStateException.class);
            } else {
                assertThat(GameStatus.of(status.value())).isEqualTo(status);
            }
        }
    }

    @Test
    @DisplayName("점수를 보이지 않는 상태는 경기 전·연기·취소뿐이다")
    void notStarted() {
        // when // then
        assertThat(Arrays.stream(GameStatus.values()).filter(GameStatus::notStarted))
                .containsExactlyInAnyOrder(GameStatus.SCHEDULED, GameStatus.POSTPONED, GameStatus.CANCELED);
    }
}
