package com.korleaguer.api.records;

import io.swagger.v3.oas.annotations.media.Schema;
import org.jspecify.annotations.Nullable;

/**
 * 홈 경기 카드 안 화제 문구 한 줄(2026-11-21 사용자 결정). 선수 × 경기마다 최대 하나다.
 * text는 맥락(처음·넘음·연속)만 말하고 그 경기 한 줄 기록의 숫자는 되풀이하지 않는다.
 * stat은 문구가 이미 말하는 활약(홈런 homeRuns, 안타 hits, 도루 stolenBases, 타점 rbi, 승 wins, 세이브 saves, 탈삼진
 * strikeouts)으로, 웹이 같은 뜻의 활약 배지를 카드에서 뺄 때 쓴다. 활약을 말하지 않는 문구는 null이다.
 * 이름은 역대 기록 종류(KoreanRecords.Stat)의 key에서 badge인 것만 온다. 아래 값 목록은 명세용이라 Stat을 바꾸면 함께 고친다.
 */
public record GameBuzz(
        long playerId,
        long gameId,
        Kind kind,
        @Schema(allowableValues = {"homeRuns", "hits", "rbi", "stolenBases", "wins", "saves", "strikeouts"})
        @Nullable String stat,
        String text) {

    /** 문구 종류. 우선순위도 이 순서다. 응답에는 이름 그대로 나간다 */
    public enum Kind {
        /** 한국인 통산 기록 넘음 */
        PASSED,
        /** 메이저 데뷔·올 시즌 처음 */
        FIRST,
        /** 연속 안타 */
        STREAK,
        /** 올 시즌 최고 경기 */
        SEASON_BEST
    }
}
