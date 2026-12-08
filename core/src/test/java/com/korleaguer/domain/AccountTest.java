package com.korleaguer.domain;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.stream.LongStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class AccountTest {

    private final Account account = new Account(Account.Provider.KAKAO, "subject", Instant.parse("2026-12-08T00:00:00Z"));

    @Test
    @DisplayName("내 선수를 바꾸면 준 순서대로 두고, 겹치는 선수는 처음 것만 남긴다")
    void replacePlayersKeepsOrderAndDropsDuplicates() {
        // when
        account.replacePlayers(List.of(3L, 1L, 3L, 2L, 1L));

        // then
        assertThat(account.getPlayerIds()).containsExactly(3L, 1L, 2L);
    }

    @Test
    @DisplayName("겹친 것을 빼면 20명 안쪽이면 받는다")
    void duplicatesDoNotCountTowardLimit() {
        // given
        List<Long> twentyWithRepeats = LongStream.rangeClosed(1, 21).map(i -> i == 21 ? 1 : i).boxed().toList();

        // when
        account.replacePlayers(twentyWithRepeats);

        // then
        assertThat(account.getPlayerIds()).hasSize(Account.MAX_PLAYERS);
    }

    @Test
    @DisplayName("21명이면 거절하고 앞 목록을 그대로 둔다")
    void rejectsMoreThanLimit() {
        // given
        account.replacePlayers(List.of(7L));

        // when // then
        assertThatThrownBy(() -> account.replacePlayers(LongStream.rangeClosed(1, 21).boxed().toList()))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(account.getPlayerIds()).containsExactly(7L);
    }
}
