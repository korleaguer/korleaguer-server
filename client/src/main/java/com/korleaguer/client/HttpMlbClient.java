package com.korleaguer.client;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.util.UriBuilder;

import java.net.URI;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 실제 MLB Stats API(statsapi.mlb.com)를 부르는 클라이언트. User-Agent·제한 시간은 ClientConfig에서 정한다.
 * - 요청마다 RateLimiter에서 차례를 기다린다(기본 1초에 1회).
 * - 다시 시도는 하지 않는다. 실패한 건은 다음 수집 때 다시 묻는다.
 * - 404는 null(목록이면 빈 목록), 403/429는 MlbBlockedException(이번 실행 중단), 그 밖의 실패는 MlbApiException이다.
 */
public class HttpMlbClient implements MlbClient {

    private static final Logger log = LoggerFactory.getLogger(HttpMlbClient.class);
    private static final int MLB = 1;
    /** 리그 전체를 물을 때 한 번에 받는 선수 수(한 시즌 타자 750명·투수 900명쯤이라 한 번에 다 온다) */
    private static final int LEAGUE_LIMIT = 2000;
    /** 한 팀 타자를 물을 때 한 번에 받는 선수 수(한 시즌 한 팀 타자는 40명 안팎이다) */
    private static final int TEAM_LIMIT = 200;
    /** 경기 번호로 일정을 물을 때 한 번에 묻는 경기 수(schedule?gamePks=, 40개 한 번에 오는 것을 확인했다) */
    static final int GAMES_PER_REQUEST = 40;

    private final RestClient restClient;
    private final RateLimiter rateLimiter;
    private final AtomicLong requestCount = new AtomicLong();

    public HttpMlbClient(RestClient restClient, RateLimiter rateLimiter) {
        this.restClient = restClient;
        this.rateLimiter = rateLimiter;
    }

    @Override
    public List<MlbPerson> getPeople(Collection<Long> personIds) {
        if (personIds.isEmpty()) {
            return List.of();
        }
        MlbResponses.People body = get("people",
                uri -> uri.path("/api/v1/people")
                        .queryParam("personIds", joined(personIds))
                        .queryParam("hydrate", "currentTeam")
                        .build(),
                MlbResponses.People.class);
        return body == null || body.people() == null ? List.of() : body.people();
    }

    @Override
    public List<MlbTransaction> getTransactions(long personId, LocalDate startDate, LocalDate endDate) {
        MlbResponses.Transactions body = get("transactions?playerId=" + personId,
                uri -> uri.path("/api/v1/transactions")
                        .queryParam("playerId", personId)
                        .queryParam("startDate", startDate)
                        .queryParam("endDate", endDate)
                        .build(),
                MlbResponses.Transactions.class);
        return body == null || body.transactions() == null ? List.of() : body.transactions();
    }

    @Override
    public MlbTeam getTeam(long teamId) {
        MlbResponses.Teams body = get("teams/" + teamId,
                uri -> uri.path("/api/v1/teams/{id}").build(teamId),
                MlbResponses.Teams.class);
        return body == null || body.teams() == null || body.teams().isEmpty() ? null : body.teams().getFirst();
    }

    @Override
    public List<MlbGameLogSplit> getGameLog(long personId, Group group, int season) {
        MlbResponses.Stats body = get("people/" + personId + "/stats gameLog " + group.value(),
                uri -> uri.path("/api/v1/people/{id}/stats")
                        .queryParam("stats", "gameLog")
                        .queryParam("group", group.value())
                        .queryParam("season", season)
                        .build(personId),
                MlbResponses.Stats.class);
        if (body == null || body.stats() == null) {
            return List.of();
        }
        return body.stats().stream()
                .filter(statGroup -> statGroup.splits() != null)
                .flatMap(statGroup -> statGroup.splits().stream())
                .toList();
    }

    @Override
    public MlbMinorGameLog getMinorGameLog(long personId, int season) {
        // gameType을 묻지 않으면 정규시즌(R)만 온다. 다른 종류가 와도 MlbMinorGameLog가 정규시즌 줄만 남긴다
        // (마이너 경기 줄의 경기 종류가 늘 REGULAR, 이슈 #190). 마이너 포스트시즌까지 보이려면 저장·경기 줄·시즌 합계를 함께 바꾼다
        MlbResponses.GameLogGroups body = get("people/" + personId + "/stats gameLog minors",
                uri -> uri.path("/api/v1/people/{id}/stats")
                        .queryParam("stats", "gameLog")
                        .queryParam("group", "hitting,pitching")
                        .queryParam("season", season)
                        .queryParam("leagueListId", "milb_all")
                        .build(personId),
                MlbResponses.GameLogGroups.class);
        if (body == null || body.stats() == null) {
            return MlbMinorGameLog.NONE;
        }
        List<MlbGameLogSplit> hitting = new ArrayList<>();
        List<MlbGameLogSplit> pitching = new ArrayList<>();
        for (MlbResponses.GameLogGroup group : body.stats()) {
            if (group.splits() == null) {
                continue;
            }
            if ("hitting".equals(group.groupName())) {
                hitting.addAll(group.splits());
            } else if ("pitching".equals(group.groupName())) {
                pitching.addAll(group.splits());
            }
        }
        return new MlbMinorGameLog(hitting, pitching);
    }

    @Override
    public List<MlbSeasonSplit> getYearByYear(long personId, Group group) {
        return seasonSplits(get("people/" + personId + "/stats yearByYear " + group.value(),
                uri -> uri.path("/api/v1/people/{id}/stats")
                        .queryParam("stats", "yearByYear")
                        .queryParam("group", group.value())
                        .queryParam("sportId", MLB)
                        .build(personId),
                MlbResponses.SeasonStats.class));
    }

    @Override
    public List<MlbSeasonSplit> getSabermetrics(long personId, Group group, int season) {
        return seasonSplits(get("people/" + personId + "/stats sabermetrics " + group.value() + " " + season,
                uri -> uri.path("/api/v1/people/{id}/stats")
                        .queryParam("stats", "sabermetrics")
                        .queryParam("group", group.value())
                        .queryParam("season", season)
                        .queryParam("sportId", MLB)
                        .build(personId),
                MlbResponses.SeasonStats.class));
    }

    @Override
    public List<MlbSeasonSplit> getLeagueSeasonStats(Group group, int season) {
        return leagueStats("season", group, season);
    }

    @Override
    public List<MlbSeasonSplit> getLeagueSabermetrics(Group group, int season) {
        return leagueStats("sabermetrics", group, season);
    }

    /**
     * 리그 전체 선수 한 번에(playerPool=ALL: 규정 타석·이닝을 못 채운 선수까지). 한 시즌 타자·투수는 1,000명이 안 된다
     * (2026: 타자 751명, 투수 868명). 받은 수가 LEAGUE_LIMIT에 닿으면 잘렸을 수 있어 경고를 남긴다.
     */
    private List<MlbSeasonSplit> leagueStats(String stats, Group group, int season) {
        List<MlbSeasonSplit> splits = leagueSplits(stats, group, season);
        if (splits.size() >= LEAGUE_LIMIT) {
            log.warn("[mlb] league {} {} {}: {} players, the list may be cut at limit {}", stats, group.value(), season,
                    splits.size(), LEAGUE_LIMIT);
        }
        return splits;
    }

    private List<MlbSeasonSplit> leagueSplits(String stats, Group group, int season) {
        return seasonSplits(get("stats " + stats + " " + group.value() + " " + season + " (league)",
                uri -> uri.path("/api/v1/stats")
                        .queryParam("stats", stats)
                        .queryParam("group", group.value())
                        .queryParam("season", season)
                        .queryParam("sportIds", MLB)
                        .queryParam("playerPool", "ALL")
                        .queryParam("limit", LEAGUE_LIMIT)
                        .build(),
                MlbResponses.SeasonStats.class));
    }

    @Override
    public List<MlbGameLogSplit> getTeamSeasonTotals(int sportId, Group group, int season) {
        MlbResponses.Stats body = get("teams/stats " + group.value() + " sport " + sportId + " " + season,
                uri -> uri.path("/api/v1/teams/stats")
                        .queryParam("stats", "season")
                        .queryParam("group", group.value())
                        .queryParam("season", season)
                        .queryParam("sportIds", sportId)
                        .build(),
                MlbResponses.Stats.class);
        if (body == null || body.stats() == null) {
            return List.of();
        }
        return body.stats().stream()
                .filter(statGroup -> statGroup.splits() != null)
                .flatMap(statGroup -> statGroup.splits().stream())
                .toList();
    }

    @Override
    public List<MlbStanding> getStandings(int season) {
        MlbResponses.Standings body = get("standings " + season,
                uri -> uri.path("/api/v1/standings")
                        .queryParam("leagueId", "103,104")
                        .queryParam("season", season)
                        .queryParam("standingsTypes", "regularSeason")
                        .build(),
                MlbResponses.Standings.class);
        if (body == null || body.records() == null) {
            return List.of();
        }
        return body.records().stream()
                .filter(group -> group.teamRecords() != null)
                .flatMap(group -> group.teamRecords().stream().map(record -> new MlbStanding(
                        group.league() == null ? null : group.league().id(),
                        group.division() == null ? null : group.division().id(), record)))
                .toList();
    }

    @Override
    public List<MlbSeasonSplit> getTeamHitting(long teamId, int season) {
        return seasonSplits(get("stats season hitting " + season + " team " + teamId,
                uri -> uri.path("/api/v1/stats")
                        .queryParam("stats", "season")
                        .queryParam("group", "hitting")
                        .queryParam("season", season)
                        .queryParam("sportIds", MLB)
                        .queryParam("teamId", teamId)
                        .queryParam("playerPool", "ALL")
                        .queryParam("limit", TEAM_LIMIT)
                        .build(),
                MlbResponses.SeasonStats.class));
    }

    private static List<MlbSeasonSplit> seasonSplits(MlbResponses.SeasonStats body) {
        if (body == null || body.stats() == null) {
            return List.of();
        }
        return body.stats().stream()
                .filter(statGroup -> statGroup.splits() != null)
                .flatMap(statGroup -> statGroup.splits().stream())
                .toList();
    }

    @Override
    public List<MlbScheduleGame> getSeasonSchedule(Collection<Long> teamIds, int season) {
        if (teamIds.isEmpty()) {
            return List.of();
        }
        return schedule("schedule season " + season, uri -> uri.path("/api/v1/schedule")
                .queryParam("sportId", MLB)
                .queryParam("teamId", joined(teamIds))
                .queryParam("season", season)
                .build());
    }

    @Override
    public List<MlbScheduleGame> getSchedule(Collection<Long> teamIds, LocalDate startDate, LocalDate endDate) {
        if (teamIds.isEmpty()) {
            return List.of();
        }
        return schedule("schedule " + startDate + "~" + endDate, uri -> uri.path("/api/v1/schedule")
                .queryParam("sportId", MLB)
                .queryParam("teamId", joined(teamIds))
                .queryParam("startDate", startDate)
                .queryParam("endDate", endDate)
                .build());
    }

    /** 경기 번호 GAMES_PER_REQUEST개씩 나눠 묻는다(hydrate=team: 팀 지명까지). */
    @Override
    public List<MlbScheduleGame> getGames(Collection<Long> gamePks) {
        List<Long> ids = gamePks.stream().distinct().sorted().toList();
        List<MlbScheduleGame> result = new ArrayList<>();
        for (int from = 0; from < ids.size(); from += GAMES_PER_REQUEST) {
            List<Long> chunk = ids.subList(from, Math.min(from + GAMES_PER_REQUEST, ids.size()));
            result.addAll(schedule("schedule gamePks (" + chunk.size() + ")", uri -> uri.path("/api/v1/schedule")
                    .queryParam("gamePks", joined(chunk))
                    .queryParam("hydrate", "team")
                    .build()));
        }
        return result;
    }

    @Override
    public MlbBoxscore getBoxscore(long gamePk) {
        return get("game/" + gamePk + "/boxscore",
                uri -> uri.path("/api/v1/game/{gamePk}/boxscore").build(gamePk),
                MlbBoxscore.class);
    }

    @Override
    public MlbPlayByPlay getPlayByPlay(long gamePk) {
        return get("game/" + gamePk + "/playByPlay",
                uri -> uri.path("/api/v1/game/{gamePk}/playByPlay").build(gamePk),
                MlbPlayByPlay.class);
    }

    @Override
    public MlbGameContent getGameContent(long gamePk) {
        return get("game/" + gamePk + "/content",
                uri -> uri.path("/api/v1/game/{gamePk}/content").build(gamePk),
                MlbGameContent.class);
    }

    @Override
    public MlbSeason getSeason(int season) {
        MlbResponses.Seasons body = get("seasons/" + season,
                uri -> uri.path("/api/v1/seasons/{season}")
                        .queryParam("sportId", MLB)
                        .build(season),
                MlbResponses.Seasons.class);
        return body == null || body.seasons() == null || body.seasons().isEmpty() ? null : body.seasons().getFirst();
    }

    @Override
    public long requestCount() {
        return requestCount.get();
    }

    private List<MlbScheduleGame> schedule(String label, Function<UriBuilder, URI> uri) {
        MlbResponses.Schedule body = get(label, uri, MlbResponses.Schedule.class);
        if (body == null || body.dates() == null) {
            return List.of();
        }
        return body.dates().stream()
                .filter(date -> date.games() != null)
                .flatMap(date -> date.games().stream())
                .toList();
    }

    /**
     * GET 한 번. 새 호출도 이 도우미로 부르면 요청 제한·요청 수 세기·오류 처리가 똑같이 붙는다.
     *
     * @param label 로그·예외 메시지에 쓸 짧은 이름
     * @return 응답 본문. 404면 null
     */
    <T> T get(String label, Function<UriBuilder, URI> uri, Class<T> type) {
        rateLimiter.acquire();
        requestCount.incrementAndGet();
        try {
            return restClient.get().uri(uri).retrieve().body(type);
        } catch (HttpClientErrorException.NotFound e) {
            return null;
        } catch (HttpClientErrorException.Forbidden | HttpClientErrorException.TooManyRequests e) {
            throw new MlbBlockedException("MLB refused " + label + ": " + e.getStatusCode().value(), e);
        } catch (RestClientException e) {
            throw new MlbApiException("MLB request failed: " + label + " (" + e.getMessage() + ")", e);
        }
    }

    private static String joined(Collection<Long> ids) {
        return ids.stream().distinct().sorted().map(String::valueOf).collect(Collectors.joining(","));
    }
}
