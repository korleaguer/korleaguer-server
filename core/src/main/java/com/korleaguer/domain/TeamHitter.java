package com.korleaguer.domain;

import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;

/**
 * 한 팀 타자 한 명의 한 시즌 기록(그 팀에서 뛴 것만, 이슈 #573). (시즌, 팀, MLB 선수 번호)마다 한 줄이다.
 * 수집기(ingest.TeamSeasonRefresher)가 팀마다 받아 덮어쓰고, 선수 페이지 '팀' 칸이 우리 선수의 팀 안 순위를 낼 때 읽는다.
 * 타석이 있는 선수만 둔다(대주자로만 나온 선수, 타석이 없는 투수는 뺀다).
 */
@Entity
public class TeamHitter {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    private int season;
    private Long mlbTeamId;
    private Long personId;
    private int games;
    private int plateAppearances;
    private int hits;
    private int homeRuns;
    private int stolenBases;

    protected TeamHitter() {
    }

    public TeamHitter(int season, Long mlbTeamId, Long personId) {
        this.season = season;
        this.mlbTeamId = mlbTeamId;
        this.personId = personId;
    }

    /** 받은 기록으로 덮어쓴다 */
    public void update(Totals totals) {
        this.games = totals.games();
        this.plateAppearances = totals.plateAppearances();
        this.hits = totals.hits();
        this.homeRuns = totals.homeRuns();
        this.stolenBases = totals.stolenBases();
    }

    /** 팀 안 순위에 쓰는 개수 기록 */
    public record Totals(int games, int plateAppearances, int hits, int homeRuns, int stolenBases) {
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

    public Long getPersonId() {
        return personId;
    }

    public int getGames() {
        return games;
    }

    public int getPlateAppearances() {
        return plateAppearances;
    }

    public int getHits() {
        return hits;
    }

    public int getHomeRuns() {
        return homeRuns;
    }

    public int getStolenBases() {
        return stolenBases;
    }
}
