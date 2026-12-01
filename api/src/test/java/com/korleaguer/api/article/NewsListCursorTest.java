package com.korleaguer.api.article;

import com.korleaguer.api.BadRequestException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** 기사 목록 다음 쪽 커서: 응답 next에 내보내는 글자와, 다음 요청의 before로 받아 읽는 글자가 짝이 맞는다 */
class NewsListCursorTest {

    @Test
    @DisplayName("다음 쪽 커서는 '발행 시각_기사 번호' 글자로 나간다")
    void encodesAsPublishedAtUnderscoreId() {
        // given
        NewsListFinder.Cursor cursor = new NewsListFinder.Cursor(Instant.parse("2026-11-30T03:15:00Z"), 42L);

        // when
        String encoded = cursor.encode();

        // then
        assertThat(encoded).isEqualTo("2026-11-30T03:15:00Z_42");
    }

    @Test
    @DisplayName("내보낸 커서 글자를 다시 읽으면 같은 자리가 된다")
    void parsesWhatItEncodes() {
        // given
        NewsListFinder.Cursor cursor = new NewsListFinder.Cursor(Instant.parse("2026-11-30T03:15:00.123Z"), 7L);

        // when
        NewsListFinder.Cursor read = NewsListFinder.Cursor.parse(cursor.encode());

        // then
        assertThat(read).isEqualTo(cursor);
    }

    @Test
    @DisplayName("다음 쪽 자리 글자가 비어 있으면 첫 쪽부터 읽는다")
    void blankIsTheTop() {
        // when // then
        assertThat(NewsListFinder.Cursor.parse(null)).isEqualTo(NewsListFinder.Cursor.TOP);
        assertThat(NewsListFinder.Cursor.parse(" ")).isEqualTo(NewsListFinder.Cursor.TOP);
    }

    @Test
    @DisplayName("커서 모양이 아닌 글자는 잘못된 요청이다")
    void malformedIsBadRequest() {
        // when // then
        assertThatThrownBy(() -> NewsListFinder.Cursor.parse("2026-11-30T03:15:00Z")).isInstanceOf(BadRequestException.class);
        assertThatThrownBy(() -> NewsListFinder.Cursor.parse("어제_42")).isInstanceOf(BadRequestException.class);
    }

    @Test
    @DisplayName("커서 글자는 64자까지 읽고 65자부터는 잘못된 요청이다")
    void readsUpTo64Characters() {
        // given
        String longest = cursorOfLength(64);
        String tooLong = cursorOfLength(65);

        // when // then
        assertThat(longest).hasSize(64);
        assertThat(NewsListFinder.Cursor.parse(longest))
                .isEqualTo(new NewsListFinder.Cursor(Instant.parse("2026-11-30T03:15:00Z"), 42L));
        assertThat(tooLong).hasSize(65);
        assertThatThrownBy(() -> NewsListFinder.Cursor.parse(tooLong)).isInstanceOf(BadRequestException.class);
    }

    /** 기사 번호 앞에 0을 채워 길이를 맞춘 커서 글자(2026-11-30T03:15:00Z_000…042). 0을 채워도 번호는 42로 읽힌다 */
    private static String cursorOfLength(int length) {
        String head = "2026-11-30T03:15:00Z_";
        return head + "0".repeat(length - head.length() - 2) + "42";
    }
}
