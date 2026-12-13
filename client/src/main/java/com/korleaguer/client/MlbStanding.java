package com.korleaguer.client;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/**
 * MLB 순위표(standings)의 팀 한 줄에 그 팀의 리그·지구 번호를 붙인 것(이슈 #573).
 * MLB 응답은 지구마다 records 한 묶음(league·division)이고, 그 안 teamRecords가 팀 줄이다.
 * 순위(divisionRank·wildCardRank)는 글자로 오고("1"), 경기 차는 "-"(1위·딱 그 자리), "9.0", "+3.0"(앞섬)처럼 온다.
 * 지구 1위는 wildCardRank가 없다.
 */
public record MlbStanding(Long leagueId, Long divisionId, TeamRecord record) {

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record TeamRecord(MlbTeam team, Integer wins, Integer losses, String divisionRank, String gamesBack,
                             String wildCardRank, String wildCardGamesBack) {
    }
}
