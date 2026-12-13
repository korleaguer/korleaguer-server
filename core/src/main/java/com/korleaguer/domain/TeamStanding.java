package com.korleaguer.domain;

import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;

/**
 * MLB 구단 하나의 한 시즌 정규시즌 순위(이슈 #573). (시즌, 팀)마다 한 줄이다.
 * 수집기(ingest.TeamSeasonRefresher)가 MLB 순위표를 받아 덮어쓰고, 선수 페이지 '팀' 칸이 읽는다.
 * gamesBack은 지구 1위와 경기 차(1위는 0)다. wildCardGamesBack은 와일드카드 마지막 자리와 경기 차로, 뒤지면 양수,
 * 앞서면 음수, 딱 마지막 자리면 0이다. 지구 1위는 와일드카드 순위가 없어 wildCardRank·wildCardGamesBack이 null이다.
 */
@Entity
public class TeamStanding {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    private int season;
    private Long mlbTeamId;
    private Long leagueId;
    private Long divisionId;
    private Integer divisionRank;
    private int wins;
    private int losses;
    private double gamesBack;
    private Integer wildCardRank;
    private Double wildCardGamesBack;

    protected TeamStanding() {
    }

    public TeamStanding(int season, Long mlbTeamId) {
        this.season = season;
        this.mlbTeamId = mlbTeamId;
    }

    /** 받은 순위로 덮어쓴다 */
    public void update(Values values) {
        this.leagueId = values.leagueId();
        this.divisionId = values.divisionId();
        this.divisionRank = values.divisionRank();
        this.wins = values.wins();
        this.losses = values.losses();
        this.gamesBack = values.gamesBack();
        this.wildCardRank = values.wildCardRank();
        this.wildCardGamesBack = values.wildCardGamesBack();
    }

    /** 순위 한 줄의 값 */
    public record Values(Long leagueId, Long divisionId, Integer divisionRank, int wins, int losses, double gamesBack,
                         Integer wildCardRank, Double wildCardGamesBack) {
    }

    public Long getId() {
        return id;
    }

    public int getSeason() {
        return season;
    }

    public Long getMlbTeamId() {
        return mlbTeamId;
    }

    public Long getLeagueId() {
        return leagueId;
    }

    public Long getDivisionId() {
        return divisionId;
    }

    public Integer getDivisionRank() {
        return divisionRank;
    }

    public int getWins() {
        return wins;
    }

    public int getLosses() {
        return losses;
    }

    public double getGamesBack() {
        return gamesBack;
    }

    public Integer getWildCardRank() {
        return wildCardRank;
    }

    public Double getWildCardGamesBack() {
        return wildCardGamesBack;
    }
}
