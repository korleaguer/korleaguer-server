package com.korleaguer.ingest;

import com.korleaguer.client.MlbSeasonSplit;
import com.korleaguer.client.MlbStanding;
import com.korleaguer.domain.TeamHitter;
import com.korleaguer.domain.TeamHitterRepository;
import com.korleaguer.domain.TeamStanding;
import com.korleaguer.domain.TeamStandingRepository;
import com.korleaguer.support.MlbTeams;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 팀 순위와 팀 타자 기록을 한 트랜잭션으로 덮어쓴다(이슈 #573). HTTP 호출은 TeamSeasonRefresher가 먼저 받아 온다.
 * 같은 값을 다시 받으면 Hibernate가 UPDATE를 보내지 않아 응답 캐시도 지워지지 않는다(config.DataChanges).
 */
@Component
@Transactional
public class TeamSeasonWriter {

    private final TeamStandingRepository standings;
    private final TeamHitterRepository hitters;

    public TeamSeasonWriter(TeamStandingRepository standings, TeamHitterRepository hitters) {
        this.standings = standings;
        this.hitters = hitters;
    }

    /**
     * 순위표 줄을 팀마다 덮어쓴다. MLB 30개 구단이 아니거나 승패·지구 경기 차를 읽을 수 없는 줄은 건너뛴다(그 팀의 지난 줄을 둔다).
     *
     * @return 저장한 팀 수
     */
    public int saveStandings(int season, List<MlbStanding> rows) {
        Map<Long, TeamStanding> saved = standings.findBySeason(season).stream()
                .collect(Collectors.toMap(TeamStanding::getMlbTeamId, Function.identity()));
        int count = 0;
        for (MlbStanding row : rows) {
            TeamStanding.Values values = values(row);
            if (values == null) {
                continue;
            }
            Long teamId = row.record().team().id();
            TeamStanding standing = saved.computeIfAbsent(teamId, id -> new TeamStanding(season, id));
            standing.update(values);
            standings.save(standing);
            count++;
        }
        return count;
    }

    /**
     * 한 팀 타자 기록을 통째로 바꾼다: 받은 줄은 덮어쓰고, 받은 줄에 없는 선수(전에 받았던 선수)는 지운다.
     * 타석이 없는 줄(대주자로만 나온 선수, 타석이 없는 투수)과 선수 번호가 없는 줄은 넣지 않는다.
     *
     * @return 저장한 타자 수
     */
    public int saveHitters(int season, long teamId, List<MlbSeasonSplit> lines) {
        Map<Long, TeamHitter.Totals> received = new LinkedHashMap<>();
        for (MlbSeasonSplit line : lines) {
            if (line.player() == null || line.player().id() == null || line.stat() == null) {
                continue;
            }
            MlbSeasonSplit.Stat stat = line.stat();
            int plateAppearances = orZero(stat.plateAppearances());
            if (plateAppearances > 0) {
                received.put(line.player().id(), new TeamHitter.Totals(orZero(stat.gamesPlayed()), plateAppearances,
                        orZero(stat.hits()), orZero(stat.homeRuns()), orZero(stat.stolenBases())));
            }
        }
        List<TeamHitter> existing = hitters.findBySeasonAndMlbTeamId(season, teamId);
        Set<Long> keep = received.keySet();
        hitters.deleteAll(existing.stream().filter(h -> !keep.contains(h.getPersonId())).toList());
        Map<Long, TeamHitter> byPerson = existing.stream()
                .filter(h -> keep.contains(h.getPersonId()))
                .collect(Collectors.toMap(TeamHitter::getPersonId, Function.identity()));
        received.forEach((personId, totals) -> {
            TeamHitter hitter = byPerson.computeIfAbsent(personId, id -> new TeamHitter(season, teamId, id));
            hitter.update(totals);
            hitters.save(hitter);
        });
        return received.size();
    }

    /** 순위표 한 줄 → 저장할 값. 쓸 수 없는 줄이면 null */
    static TeamStanding.Values values(MlbStanding row) {
        MlbStanding.TeamRecord record = row.record();
        if (record == null || record.team() == null || !MlbTeams.isClub(record.team().id())
                || record.wins() == null || record.losses() == null) {
            return null;
        }
        Double gamesBack = gamesBack(record.gamesBack());
        if (gamesBack == null) {
            return null;
        }
        Integer wildCardRank = number(record.wildCardRank());
        // 지구 1위는 와일드카드 순위가 없다. 그때 '-'는 '딱 마지막 자리'가 아니라 '해당 없음'이다
        Double wildCardGamesBack = wildCardRank == null ? null : gamesBack(record.wildCardGamesBack());
        return new TeamStanding.Values(row.leagueId(), row.divisionId(), number(record.divisionRank()),
                record.wins(), record.losses(), gamesBack, wildCardRank, wildCardGamesBack);
    }

    /** 경기 차 글자 → 수. '-'는 0(1위·딱 그 자리), '+3.0'은 앞섬이라 -3.0이다. 읽을 수 없으면 null */
    static Double gamesBack(String text) {
        if (text == null || text.isBlank()) {
            return null;
        }
        String value = text.trim();
        if (value.equals("-")) {
            return 0.0;
        }
        try {
            return value.startsWith("+") ? -Double.parseDouble(value.substring(1)) : Double.parseDouble(value);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static Integer number(String text) {
        try {
            return text == null ? null : Integer.valueOf(text.trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static int orZero(Integer value) {
        return Objects.requireNonNullElse(value, 0);
    }
}
