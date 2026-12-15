package com.korleaguer;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class AppConfigClockTest {

    private final AppConfig config = new AppConfig();

    @Test
    @DisplayName("시작 시각을 비우면 서버 시계는 실제 시각이다")
    void blankStartUsesRealTime() {
        // given
        Instant before = Clock.systemUTC().instant();

        // when
        Instant now = config.clock("").instant();

        // then
        assertThat(now).isBetween(before, Clock.systemUTC().instant());
    }

    @Test
    @DisplayName("시작 시각을 주면 서버 시계가 개막 전날 그 시각에서 출발한다")
    void startMovesClockToThatInstant() {
        // given
        Instant openingEve = Instant.parse("2027-03-23T15:00:00Z");

        // when
        Instant now = config.clock("2027-03-23T15:00:00Z").instant();

        // then
        assertThat(Duration.between(openingEve, now)).isBetween(Duration.ZERO, Duration.ofSeconds(5));
    }

    @Test
    @DisplayName("시작 시각에 날짜만 적으면 어떤 형식을 써야 하는지 알려 주며 시작을 멈춘다")
    void dateOnlyStartFailsWithFormatHint() {
        // given
        String dateOnly = "2027-03-23";

        // when, then
        assertThatThrownBy(() -> config.clock(dateOnly))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("2027-03-23T13:00:00Z");
    }
}
