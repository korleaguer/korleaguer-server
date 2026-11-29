package com.korleaguer.ingest;

import static com.korleaguer.client.MlbSeasonSplit.sum;

import com.korleaguer.client.MlbApiException;
import com.korleaguer.client.MlbBlockedException;
import com.korleaguer.client.MlbClient;
import com.korleaguer.client.MlbSeasonSplit;
import com.korleaguer.config.CurrentSeason;
import com.korleaguer.domain.Player;
import com.korleaguer.domain.PlayerCareerSeason;
import com.korleaguer.domain.PlayerCareerSeasonRepository;
import com.korleaguer.domain.PlayerLeaguePosition;
import com.korleaguer.domain.PlayerLeaguePositionRepository;
import com.korleaguer.domain.PlayerRepository;
import com.korleaguer.domain.PlayerSeasonMetric;
import com.korleaguer.domain.Role;
import com.korleaguer.support.BaseballMath;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Instant;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.BiFunction;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 선수 화면의 'MLB 안 위치'와 지난 시즌 표에 쓸 기록을 받아 저장한다(이슈 #133).
 * <ul>
 *   <li>선수마다 하루(UTC 날짜)에 한 번. 정규시즌 중에도 끝난 뒤에도 받는다. 지금 시즌 위치 줄(player_league_position)은
 *       리그 기록에 없어도 남겨 '오늘 받았음' 표시로 쓴다.</li>
 *   <li>리그 전체: 그 실행에서 묶음(타격·투구)마다 한 번씩 시즌 합계와 sabermetrics를 받아(묶음마다 2번) 우리 선수의 값과
 *       위치를 계산한다(LeaguePositions). 우리 선수에 투수가 없으면 투구는 묻지 않는다.</li>
 *   <li>시즌별 기록: 선수마다 yearByYear 1번(player_career_season. 같은 수집 실행에서 다른 갱신이 이미 받았으면 그 응답,
 *       SharedYearByYear). 지금 시즌 지표(wRC+·ERA-·WAR)는 리그 전체 값을 쓰고,
 *       지난 시즌 지표는 선수별 sabermetrics로 시즌마다 한 번만 묻는다(시즌이 끝나 지난 시즌이 되면 그때 한 번).</li>
 *   <li>403/429면 그대로 던져 그 실행을 멈춘다. 리그 전체가 실패하면 그 묶음 선수를 모두 건너뛰고 다음 수집 때 다시 묻는다.
 *       시즌별 기록만 실패하면 위치는 저장하고(오늘 받았음) 시즌별 기록은 다음 날 다시 묻는다
 *       (한 선수 때문에 리그 전체를 12분마다 다시 받지 않게).</li>
 * </ul>
 */
@Component
public class LeaguePositionRefresher {

    private static final Logger log = LoggerFactory.getLogger(LeaguePositionRefresher.class);

    private final MlbClient client;
    private final SharedYearByYear yearByYear;
    private final PlayerRepository players;
    private final PlayerLeaguePositionRepository positions;
    private final PlayerCareerSeasonRepository careerSeasons;
    private final SeasonStatWriter writer;
    private final CurrentSeason currentSeason;
    private final Clock clock;

    public LeaguePositionRefresher(MlbClient client, SharedYearByYear yearByYear, PlayerRepository players,
                                   PlayerLeaguePositionRepository positions, PlayerCareerSeasonRepository careerSeasons,
                                   SeasonStatWriter writer, CurrentSeason currentSeason, Clock clock) {
        this.client = client;
        this.yearByYear = yearByYear;
        this.players = players;
        this.positions = positions;
        this.careerSeasons = careerSeasons;
        this.writer = writer;
        this.currentSeason = currentSeason;
        this.clock = clock;
    }

    /**
     * 오늘 아직 받지 않은 선수의 MLB 안 위치와 시즌별 기록을 받는다.
     *
     * @return 수집 기록 메시지에 붙일 한 줄. 할 일이 없었으면 빈 문자열
     * @throws MlbBlockedException 403/429
     */
    public String refresh() {
        int season = currentSeason.current();
        Instant now = clock.instant();
        Instant startOfDay = UtcDay.startOf(now);
        Set<Long> fresh = Set.copyOf(positions.findPlayerIdsFetchedSince(season, startOfDay));
        List<Player> due = players.findByMlbIdIsNotNull().stream()
                .filter(p -> !fresh.contains(p.getId()))
                .toList();
        if (due.isEmpty()) {
            return "";
        }
        League league = new League(season);
        int done = 0;
        int failed = 0;
        int careerFailed = 0;
        for (Player player : due) {
            try {
                if (!refresh(player, season, now, league)) {
                    careerFailed++;
                }
                done++;
            } catch (MlbBlockedException e) {
                throw e;
            } catch (MlbApiException e) {
                log.warn("[mlb] {}: league position failed, will retry next ingest ({})", player.getNameKo(),
                        e.getMessage());
                failed++;
            }
        }
        return "MLB 안 위치 " + done + "명" + (failed > 0 ? ", 실패 " + failed + "명" : "")
                + (careerFailed > 0 ? ", 시즌별 기록 실패 " + careerFailed + "명" : "");
    }

    /** @return 시즌별 기록까지 받았으면 true. 시즌별 기록만 실패했으면 false(위치는 저장했다) */
    private boolean refresh(Player player, int season, Instant now, League league) {
        Role role = player.role();
        MlbClient.Group group = MlbClient.Group.of(role);
        PlayerSeasonMetric.Group rowGroup = PlayerSeasonMetric.Group.of(role);
        long mlbId = player.getMlbId();

        PlayerLeaguePosition.Hitting hitting = null;
        PlayerLeaguePosition.Pitching pitching = null;
        SeasonStatWriter.SeasonMetrics currentMetrics = new SeasonStatWriter.SeasonMetrics(null, null, null);
        if (role == Role.PITCHER) {
            Map<Long, LeaguePositions.PitcherLine> pitchers = league.pitchers();
            LeaguePositions.PitcherLine me = pitchers.get(mlbId);
            if (me != null) {
                pitching = LeaguePositions.pitching(me, pitchers.values());
                currentMetrics = new SeasonStatWriter.SeasonMetrics(null, me.eraMinus(), me.war());
            }
        } else {
            Map<Long, LeaguePositions.HitterLine> hitters = league.hitters();
            LeaguePositions.HitterLine me = hitters.get(mlbId);
            if (me != null) {
                hitting = LeaguePositions.hitting(me, hitters.values());
                currentMetrics = new SeasonStatWriter.SeasonMetrics(me.wrcPlus(), null, me.war());
            }
        }

        // 위치 줄이 '오늘 받았음' 표시다. 아래 시즌별 기록이 실패해도 오늘은 리그 전체를 다시 받지 않게 먼저 쓴다
        writer.saveLeaguePosition(player.getId(), season, rowGroup, hitting, pitching, now);
        try {
            refreshCareer(player, group, rowGroup, season, currentMetrics, now);
            return true;
        } catch (MlbBlockedException e) {
            throw e;
        } catch (MlbApiException e) {
            log.warn("[mlb] {}: career seasons failed, will retry tomorrow ({})", player.getNameKo(), e.getMessage());
            return false;
        }
    }

    private void refreshCareer(Player player, MlbClient.Group group, PlayerSeasonMetric.Group rowGroup, int season,
                               SeasonStatWriter.SeasonMetrics currentMetrics, Instant now) {
        long mlbId = player.getMlbId();
        Map<Integer, PlayerCareerSeason.Totals> totals = careerTotals(yearByYear.get(mlbId, group), player.role());
        Map<Integer, PlayerCareerSeason> saved = careerSeasons.findNewestFirst(player.getId(), rowGroup).stream()
                .collect(Collectors.toMap(PlayerCareerSeason::getSeason, Function.identity(), (a, b) -> a));
        Map<Integer, SeasonStatWriter.SeasonMetrics> metrics = new HashMap<>();
        for (int year : totals.keySet()) {
            if (year == season) {
                metrics.put(year, currentMetrics);
            } else if (saved.get(year) == null || saved.get(year).getMetricsFetchedAt() == null) {
                // 지난 시즌 지표는 바뀌지 않으므로 한 번만 묻는다(지금 시즌이던 줄은 시즌이 지난 뒤 처음 한 번)
                metrics.put(year, SeasonMetricRefresher.sabermetrics(client.getSabermetrics(mlbId, group, year)));
            }
        }
        writer.saveCareerSeasons(player.getId(), rowGroup, season, totals, metrics, now);
    }

    /**
     * yearByYear 줄들 → 시즌마다 합계. 쓸 줄은 MlbSeasonSplit.pick으로 고르고(팀 번호는 팀별 줄에서 뛴 순서로),
     * 고른 줄이 여럿이면(합친 줄이 없는 여러 팀 시즌) 개수 기록만 더한다(타율·OPS·평균자책점은 모른다).
     */
    static Map<Integer, PlayerCareerSeason.Totals> careerTotals(List<MlbSeasonSplit> splits, Role role) {
        Map<Integer, PlayerCareerSeason.Totals> result = new TreeMap<>();
        MlbSeasonSplit.bySeason(splits).forEach((year, lines) -> {
            Set<Long> teamIds = new LinkedHashSet<>();
            lines.stream().filter(l -> l.team() != null && l.team().id() != null).forEach(l -> teamIds.add(l.team().id()));
            List<MlbSeasonSplit> used = MlbSeasonSplit.pick(lines);
            result.put(year, used.size() == 1 ? totals(used.getFirst().stat(), role, List.copyOf(teamIds))
                    : summed(used, role, List.copyOf(teamIds)));
        });
        return result;
    }

    private static PlayerCareerSeason.Totals totals(MlbSeasonSplit.Stat stat, Role role, List<Long> teamIds) {
        return keepFor(role, new PlayerCareerSeason.Totals(teamIds, stat.gamesPlayed(), stat.plateAppearances(),
                BaseballMath.decimal(stat.avg()), stat.homeRuns(), BaseballMath.decimal(stat.ops()),
                BaseballMath.outsFromInnings(stat.inningsPitched()), BaseballMath.decimal(stat.era()),
                stat.strikeOuts()));
    }

    /** 여러 줄을 더하면 비율(타율·OPS·평균자책점)은 모른다 */
    private static PlayerCareerSeason.Totals summed(List<MlbSeasonSplit> lines, Role role, List<Long> teamIds) {
        return keepFor(role, new PlayerCareerSeason.Totals(teamIds, sum(lines, MlbSeasonSplit.Stat::gamesPlayed),
                sum(lines, MlbSeasonSplit.Stat::plateAppearances), null, sum(lines, MlbSeasonSplit.Stat::homeRuns), null,
                sum(lines, s -> BaseballMath.outsFromInnings(s.inningsPitched())), null,
                sum(lines, MlbSeasonSplit.Stat::strikeOuts)));
    }

    /** 역할에 맞는 칸만 남긴다: 투수는 이닝·평균자책점·탈삼진, 타자는 타석·타율·홈런·OPS. 경기 수와 팀은 둘 다 둔다 */
    private static PlayerCareerSeason.Totals keepFor(Role role, PlayerCareerSeason.Totals all) {
        return role == Role.PITCHER
                ? new PlayerCareerSeason.Totals(all.teamIds(), all.games(), null, null, null, null, all.inningsOuts(),
                        all.era(), all.strikeouts())
                : new PlayerCareerSeason.Totals(all.teamIds(), all.games(), all.plateAppearances(), all.battingAvg(),
                        all.homeRuns(), all.ops(), null, null, null);
    }

    /**
     * 한 번 실행하는 동안 받은 리그 전체 기록. 묶음마다 처음 필요할 때 한 번만 묻는다.
     * 묻다 실패한 묶음은 그 실행에서 다시 묻지 않는다(그 묶음 선수는 모두 실패로 센다).
     */
    private final class League {

        private final int season;
        private final Set<MlbClient.Group> failed = EnumSet.noneOf(MlbClient.Group.class);
        private Map<Long, LeaguePositions.HitterLine> hitters;
        private Map<Long, LeaguePositions.PitcherLine> pitchers;

        League(int season) {
            this.season = season;
        }

        Map<Long, LeaguePositions.HitterLine> hitters() {
            if (hitters == null) {
                hitters = fetch(MlbClient.Group.HITTING, LeaguePositions::hitters);
            }
            return hitters;
        }

        Map<Long, LeaguePositions.PitcherLine> pitchers() {
            if (pitchers == null) {
                pitchers = fetch(MlbClient.Group.PITCHING, LeaguePositions::pitchers);
            }
            return pitchers;
        }

        private <T> Map<Long, T> fetch(MlbClient.Group group,
                                       BiFunction<List<MlbSeasonSplit>, List<MlbSeasonSplit>, Map<Long, T>> build) {
            if (failed.contains(group)) {
                throw new MlbApiException("league " + group.value() + " " + season + " failed earlier in this run",
                        null);
            }
            try {
                return build.apply(client.getLeagueSeasonStats(group, season),
                        client.getLeagueSabermetrics(group, season));
            } catch (MlbApiException e) {
                failed.add(group);
                throw e;
            }
        }
    }
}
