package com.korleaguer.client;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/**
 * 일정의 경기 한 개(schedule의 dates[].games[]).
 * gameDate는 시작 시각(UTC, 예: 2026-09-26T20:05:00Z), officialDate는 공식 날짜(미국 날짜)다.
 * gameType: R 정규시즌, F·D·L·W 포스트시즌, S 시범경기, E 친선경기, A 올스타.
 * 연기된 경기는 원래 날짜와 다시 잡힌 날짜에 같은 gamePk로 두 번 나올 수 있다.
 * 시작 시각을 아직 정하지 않은 경기는 status.startTimeTBD가 true이고 gameDate는 임시 시각이다(2027 일정은 대개 07:33Z, 08:33Z,
 * 10:33Z). 끝난 경기에도 true가 남아 있을 수 있는데, 그때 gameDate는 실제 시각이다.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record MlbScheduleGame(
        Long gamePk,
        String gameType,
        String season,
        String gameDate,
        String officialDate,
        Status status,
        Teams teams,
        Venue venue,
        String doubleHeader,
        Integer gameNumber) {

    /** startTimeTBD는 시작 시각이 아직 정해지지 않았다는 표시다. 응답에 없으면 null이다. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Status(String abstractGameState, String codedGameState, String detailedState,
                         Boolean startTimeTBD) {

        public Status(String abstractGameState, String codedGameState, String detailedState) {
            this(abstractGameState, codedGameState, detailedState, null);
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Teams(Side away, Side home) {
    }

    /** score는 경기 전이면 없다. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Side(MlbTeam team, Integer score) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Venue(String name) {
    }
}
