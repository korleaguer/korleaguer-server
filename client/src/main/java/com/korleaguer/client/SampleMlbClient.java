package com.korleaguer.client;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import org.springframework.core.io.ClassPathResource;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Stream;

/**
 * 샘플 모드(테스트·오프라인)에서 쓰는 MLB 클라이언트. 네트워크를 쓰지 않는다.
 * resources/sample/mlb.json(MLB 응답과 같은 모양, 지어낸 값이며 실제 기록이 아니다)을 읽어 실제 API처럼 걸러서 돌려준다.
 * MLB 30개 구단은 팀 조회를 하지 않으므로 teams에는 마이너 팀만 둔다.
 */
public class SampleMlbClient implements MlbClient {

    private static final String SAMPLE_PATH = "sample/mlb.json";

    private final Data data;
    private final AtomicLong requestCount = new AtomicLong();

    public SampleMlbClient(JsonMapper jsonMapper) {
        this(read(jsonMapper));
    }

    /** 데이터를 직접 넣는 생성자(테스트에서 상황을 만들 때 쓴다) */
    public SampleMlbClient(Data data) {
        this.data = data;
    }

    @Override
    public List<MlbPerson> getPeople(Collection<Long> personIds) {
        requestCount.incrementAndGet();
        return data.people().stream().filter(p -> personIds.contains(p.id())).toList();
    }

    @Override
    public List<MlbTransaction> getTransactions(long personId, LocalDate startDate, LocalDate endDate) {
        requestCount.incrementAndGet();
        return data.transactions().stream()
                .filter(t -> t.person() != null && Objects.equals(t.person().id(), personId))
                .filter(t -> within(t.date(), startDate, endDate))
                .toList();
    }

    @Override
    public MlbTeam getTeam(long teamId) {
        requestCount.incrementAndGet();
        return data.teams().stream().filter(t -> Objects.equals(t.id(), teamId)).findFirst().orElse(null);
    }

    @Override
    public List<MlbGameLogSplit> getGameLog(long personId, Group group, int season) {
        requestCount.incrementAndGet();
        List<MlbGameLogSplit> logs = group == Group.HITTING ? data.hittingLogs() : data.pitchingLogs();
        return logs.stream()
                .filter(s -> s.player() != null && Objects.equals(s.player().id(), personId))
                .filter(s -> String.valueOf(season).equals(s.season()))
                .toList();
    }

    @Override
    public MlbMinorGameLog getMinorGameLog(long personId, int season) {
        requestCount.incrementAndGet();
        MlbMinorGames counts = data.minorGames().get(personId);
        return counts == null ? MlbMinorGameLog.NONE : madeUpMinorLog(personId, season, counts, minorTeamOf(personId));
    }

    /** 샘플 선수의 지금 팀이 마이너 팀(트리플A ~ 루키)이면 그 팀, 아니면 null */
    private MlbTeam minorTeamOf(long personId) {
        return data.people().stream()
                .filter(p -> Objects.equals(p.id(), personId) && p.currentTeam() != null)
                .map(p -> data.teams().stream()
                        .filter(t -> Objects.equals(t.id(), p.currentTeam().id()))
                        .findFirst().orElse(null))
                .filter(t -> t != null && t.sportId() != null && MINOR_LEVELS.containsKey(t.sportId()))
                .findFirst()
                .orElse(null);
    }

    /**
     * 샘플 마이너 경기별 기록(지어낸 값). 경기 수(minorGames)만큼 그 시즌 9월 20일부터 하루씩 거슬러 올라가며 만든다.
     * 같은 번째 타격·투구 경기는 같은 경기(gamePk)다. 숫자는 순번으로 정해 늘 같은 값이 나온다.
     * 팀은 선수의 지금 마이너 팀이다(선수 정보와 맞아야 카드에 단계가 붙는다). 모르면 '샘플 트리플A 팀'.
     */
    static MlbMinorGameLog madeUpMinorLog(long personId, int season, MlbMinorGames counts, MlbTeam minorTeam) {
        MlbTeam team = minorTeam == null ? MADE_UP_MINOR_TEAM : minorTeam;
        MlbGameLogSplit.Sport sport = minorTeam == null ? new MlbGameLogSplit.Sport(11L, "AAA")
                : new MlbGameLogSplit.Sport(minorTeam.sportId(), MINOR_LEVELS.get(minorTeam.sportId()));
        LocalDate last = LocalDate.of(season, 9, 20);
        List<MlbGameLogSplit> hitting = new ArrayList<>();
        for (int i = 0; i < counts.hitting(); i++) {
            hitting.add(madeUpSplit(personId, season, last.minusDays(counts.hitting() - 1L - i), i, madeUpHitting(i),
                    team, sport));
        }
        List<MlbGameLogSplit> pitching = new ArrayList<>();
        for (int i = 0; i < counts.pitching(); i++) {
            pitching.add(madeUpSplit(personId, season, last.minusDays(counts.pitching() - 1L - i), i, madeUpPitching(i),
                    team, sport));
        }
        return new MlbMinorGameLog(hitting, pitching);
    }

    /** MLB sport.id → 마이너 단계 약어 */
    private static final Map<Long, String> MINOR_LEVELS = Map.of(11L, "AAA", 12L, "AA", 13L, "A+", 14L, "A", 16L, "ROK");

    private static final int[] MADE_UP_HITS = {1, 0, 2, 1, 0, 1, 3, 0, 1, 2};
    private static final MlbTeam MADE_UP_MINOR_TEAM = new MlbTeam(990001L, "샘플 트리플A 팀", null, null, null);
    // 상대는 실제 트리플A 팀 번호를 돌려 쓴다(한국어 이름·로고가 보이게). 경기 결과는 지어낸 값이다
    private static final List<MlbTeam> MADE_UP_OPPONENTS = List.of(
            new MlbTeam(445L, "Columbus Clippers", null, null, null, "Columbus"),
            new MlbTeam(512L, "Toledo Mud Hens", null, null, null, "Toledo"),
            new MlbTeam(556L, "Nashville Sounds", null, null, null, "Nashville"),
            new MlbTeam(451L, "Iowa Cubs", null, null, null, "Iowa"));
    private static final long MADE_UP_GAME_PK_BASE = 9_000_000_000L;

    private static MlbGameLogSplit madeUpSplit(long personId, int season, LocalDate date, int i, MlbStat stat,
                                               MlbTeam team, MlbGameLogSplit.Sport sport) {
        // 시즌·선수·순번으로 겹치지 않게 만든다(실제 MLB 번호와도 겹치지 않는 큰 수)
        long gamePk = MADE_UP_GAME_PK_BASE + (season % 100) * 100_000_000L + (personId % 100_000) * 1_000 + i;
        return new MlbGameLogSplit(String.valueOf(season), date.toString(), "R", i % 2 == 0, i % 3 != 1,
                team, MADE_UP_OPPONENTS.get(i % MADE_UP_OPPONENTS.size()), new MlbGameLogSplit.GameRef(gamePk),
                MlbPerson.of(personId, null, null), stat, sport);
    }

    /**
     * 지어낸 마이너 경기 한 개의 일정. 미국 저녁 7시 5분(동부 여름 시간) 시작, 끝난 경기이고 점수는 경기별 기록의 승패와 맞춘다.
     * 팀은 경기별 기록의 팀 그대로다(상대 팀에는 지명 franchiseName이 있다).
     */
    static MlbScheduleGame madeUpMinorGame(MlbGameLogSplit split) {
        int i = (int) (split.gamePk() % 1_000);
        int mine = Boolean.TRUE.equals(split.isWin()) ? 3 + i % 4 : 1 + i % 3;
        int theirs = Boolean.TRUE.equals(split.isWin()) ? mine - 1 - i % 2 : mine + 1 + i % 2;
        boolean home = Boolean.TRUE.equals(split.isHome());
        MlbScheduleGame.Side us = new MlbScheduleGame.Side(split.team(), mine);
        MlbScheduleGame.Side them = new MlbScheduleGame.Side(split.opponent(), theirs);
        return new MlbScheduleGame(split.gamePk(), "R", split.season(), split.date() + "T23:05:00Z", split.date(),
                new MlbScheduleGame.Status("Final", "F", "Final"),
                new MlbScheduleGame.Teams(home ? them : us, home ? us : them), null, "N", 1);
    }

    private static MlbStat madeUpHitting(int i) {
        int hits = MADE_UP_HITS[i % MADE_UP_HITS.length];
        int homeRuns = i % 7 == 3 && hits > 0 ? 1 : 0;
        int walks = i % 4 == 0 ? 1 : 0;
        int rbi = homeRuns + (i % 3 == 0 ? 1 : 0);
        int stolenBases = i % 9 == 5 ? 1 : 0;
        return new MlbStat(1, 1, 4, hits > 0 ? 1 : 0, hits, 0, 0, homeRuns, rbi, walks, 1, 0, stolenBases, 0, 4 + walks,
                hits + 3 * homeRuns, null, null, null, null, null, null, null, null, null);
    }

    private static MlbStat madeUpPitching(int i) {
        int outs = i % 5 == 2 ? 6 : 3;
        int runs = i % 5 == 4 ? 1 : 0;
        return new MlbStat(1, 0, null, runs, i % 3 == 0 ? 1 : 0, null, null, 0, null, i % 4 == 1 ? 1 : 0, 1 + i % 2,
                null, null, null, null, null, outs, null, runs, 15, 0, runs > 0 && i % 10 == 4 ? 1 : 0, i % 6 == 3 ? 1 : 0,
                i % 6 == 1 ? 1 : 0, 0);
    }

    @Override
    public List<MlbSeasonSplit> getYearByYear(long personId, Group group) {
        requestCount.incrementAndGet();
        return data.yearByYear().stream()
                .filter(s -> isOf(s, personId, group))
                .toList();
    }

    @Override
    public List<MlbSeasonSplit> getSabermetrics(long personId, Group group, int season) {
        requestCount.incrementAndGet();
        return data.sabermetrics().stream()
                .filter(s -> isOf(s, personId, group))
                .filter(s -> String.valueOf(season).equals(s.season()))
                .toList();
    }

    private static boolean isOf(MlbSeasonSplit split, long personId, Group group) {
        return split.player() != null && Objects.equals(split.player().id(), personId) && isOf(split, group);
    }

    private static boolean isOf(MlbSeasonSplit split, Group group) {
        return split.group() != null && group.value().equals(split.group().displayName());
    }

    /**
     * 샘플 리그 전체 시즌 합계: 우리 선수의 그 시즌 yearByYear 줄 + 지어낸 리그 선수(madeUpLeague).
     * 그 시즌 우리 선수 줄이 하나도 없으면 시즌 전으로 보고 빈 목록이다.
     */
    @Override
    public List<MlbSeasonSplit> getLeagueSeasonStats(Group group, int season) {
        requestCount.incrementAndGet();
        return league(data.yearByYear(), group, season, false);
    }

    /** 샘플 리그 전체 고급 지표: 우리 선수의 그 시즌 sabermetrics 줄 + 지어낸 리그 선수(madeUpLeague) */
    @Override
    public List<MlbSeasonSplit> getLeagueSabermetrics(Group group, int season) {
        requestCount.incrementAndGet();
        return league(data.sabermetrics(), group, season, true);
    }

    /**
     * 샘플 데이터에는 팀별 시즌 합계가 없어 빈 목록이다. 그래서 샘플 모드의 리그 평균은 비어 있다.
     * 외부에 묻지 않으므로 요청 수에도 넣지 않는다
     */
    @Override
    public List<MlbGameLogSplit> getTeamSeasonTotals(int sportId, Group group, int season) {
        return List.of();
    }

    private List<MlbSeasonSplit> league(List<MlbSeasonSplit> ourLines, Group group, int season, boolean sabermetrics) {
        boolean started = data.yearByYear().stream()
                .anyMatch(s -> isOf(s, group) && String.valueOf(season).equals(s.season()));
        if (!started) {
            return List.of();
        }
        List<MlbSeasonSplit> lines = new ArrayList<>(ourLines.stream()
                .filter(s -> isOf(s, group) && String.valueOf(season).equals(s.season()))
                .toList());
        lines.addAll(madeUpLeague(group, season, sabermetrics));
        return lines;
    }

    /** 샘플 리그의 지어낸 선수 수(묶음마다) */
    static final int MADE_UP_LEAGUE_SIZE = 240;

    /**
     * 샘플 리그의 지어낸 선수들(실제 기록이 아니다). 우리 선수의 백분위가 그럴듯하게 퍼지도록 값마다 MLB와 비슷한 범위에
     * 고르게 깔고, 값마다 순서를 섞어(서로 다른 곱수) 한 선수가 모든 값에서 같은 자리에 있지 않게 한다. 늘 같은 값이 나온다.
     * 타자는 60~659타석(100타석 미만도 섞는다), 투수는 10~199⅔이닝이다.
     */
    static List<MlbSeasonSplit> madeUpLeague(Group group, int season, boolean sabermetrics) {
        List<MlbSeasonSplit> lines = new ArrayList<>();
        for (int k = 0; k < MADE_UP_LEAGUE_SIZE; k++) {
            boolean hitting = group == Group.HITTING;
            MlbPerson person = MlbPerson.of((hitting ? 9_800_000L : 9_850_000L) + k,
                    (hitting ? "Sample Hitter " : "Sample Pitcher ") + (k + 1), null);
            MlbSeasonSplit.Stat stat = hitting ? madeUpHitter(k, sabermetrics) : madeUpPitcher(k, sabermetrics);
            lines.add(new MlbSeasonSplit(String.valueOf(season), 1, null, person, null, stat));
        }
        return lines;
    }

    private static MlbSeasonSplit.Stat madeUpHitter(int k, boolean sabermetrics) {
        int plateAppearances = 60 + (k * 97) % 600;
        double per600 = plateAppearances / 600.0;
        if (!sabermetrics) {
            return new MlbSeasonSplit.Stat(plateAppearances, null, null, null, null, null);
        }
        double wrcPlus = 40 + 120 * spread(k, 7);
        double war = (-1.5 + 7 * spread(k, 11)) * per600;
        double baseRunning = (-5 + 10 * spread(k, 13)) * per600;
        double fielding = (-15 + 30 * spread(k, 17)) * per600;
        return new MlbSeasonSplit.Stat(null, null, null, cents(wrcPlus), null, cents(war), null, null, null, null, null,
                null, null, null, null, cents(baseRunning), cents(fielding), 0.0, null);
    }

    private static MlbSeasonSplit.Stat madeUpPitcher(int k, boolean sabermetrics) {
        int outs = 30 + (k * 67) % 570;
        if (sabermetrics) {
            double eraMinus = 50 + 100 * spread(k, 13);
            double fipMinus = 55 + 90 * spread(k, 17);
            double war = (-0.5 + 3.5 * spread(k, 19)) * outs / 540.0;
            return new MlbSeasonSplit.Stat(null, null, null, null, cents(eraMinus), cents(war), null, null, null, null,
                    null, null, null, null, null, null, null, null, cents(fipMinus));
        }
        int battersFaced = (int) Math.round(outs * 4.3 / 3);
        int strikeouts = (int) Math.round(battersFaced * (0.14 + 0.20 * spread(k, 7)));
        int walks = (int) Math.round(battersFaced * (0.04 + 0.08 * spread(k, 11)));
        return new MlbSeasonSplit.Stat(null, outs / 3 + "." + outs % 3, null, null, null, null, null, null, strikeouts,
                walks, battersFaced, null, null, null, null, null, null, null, null);
    }

    /** k번째 지어낸 선수의 0~1 사이 자리. step(MADE_UP_LEAGUE_SIZE와 서로소)마다 순서가 다르다 */
    private static double spread(int k, int step) {
        return ((k * step) % MADE_UP_LEAGUE_SIZE + 0.5) / MADE_UP_LEAGUE_SIZE;
    }

    private static double cents(double value) {
        return Math.round(value * 100) / 100.0;
    }

    /** 샘플 순위표의 지구: 팀 번호 → {리그, 지구}. 샘플 일정에 나오는 팀만 둔다 */
    private static final Map<Long, long[]> SAMPLE_DIVISIONS = Map.ofEntries(
            Map.entry(137L, new long[]{104, 203}), Map.entry(119L, new long[]{104, 203}),
            Map.entry(135L, new long[]{104, 203}), Map.entry(109L, new long[]{104, 203}),
            Map.entry(115L, new long[]{104, 203}), Map.entry(158L, new long[]{104, 205}),
            Map.entry(134L, new long[]{104, 205}), Map.entry(112L, new long[]{104, 205}),
            Map.entry(144L, new long[]{104, 204}), Map.entry(120L, new long[]{104, 204}),
            Map.entry(121L, new long[]{104, 204}), Map.entry(142L, new long[]{103, 202}),
            Map.entry(118L, new long[]{103, 202}), Map.entry(114L, new long[]{103, 202}));

    /**
     * 샘플 순위표: 샘플 일정의 그 시즌 끝난 정규시즌 경기로 팀마다 승패를 세고, 지구(SAMPLE_DIVISIONS)마다 승이 많은 순으로 줄 세운다.
     * 와일드카드는 실제 규칙이 아니라 같은 리그 지구 2위 이하 팀 중 가장 앞선 팀을 마지막 자리로 보고 지어낸다. 끝난 경기가 없으면 빈 목록
     */
    @Override
    public List<MlbStanding> getStandings(int season) {
        requestCount.incrementAndGet();
        Map<Long, int[]> record = new LinkedHashMap<>();
        for (MlbScheduleGame game : data.schedule()) {
            MlbScheduleGame.Teams teams = game.teams();
            if (!String.valueOf(season).equals(game.season()) || !"R".equals(game.gameType()) || teams == null
                    || game.status() == null || !"Final".equals(game.status().abstractGameState())
                    || teams.home().score() == null || teams.away().score() == null) {
                continue;
            }
            boolean homeWon = teams.home().score() > teams.away().score();
            count(record, teams.home().team().id(), homeWon);
            count(record, teams.away().team().id(), !homeWon);
        }
        Map<Long, List<Map.Entry<Long, int[]>>> divisions = new LinkedHashMap<>();
        record.entrySet().stream()
                .filter(e -> SAMPLE_DIVISIONS.containsKey(e.getKey()))
                .sorted((a, b) -> b.getValue()[0] != a.getValue()[0] ? b.getValue()[0] - a.getValue()[0]
                        : a.getValue()[1] - b.getValue()[1])
                .forEach(e -> divisions.computeIfAbsent(SAMPLE_DIVISIONS.get(e.getKey())[1], d -> new ArrayList<>())
                        .add(e));
        Map<Long, int[]> wildCardLine = new LinkedHashMap<>();
        divisions.values().stream().flatMap(teams -> teams.stream().skip(1))
                .forEach(e -> wildCardLine.putIfAbsent(SAMPLE_DIVISIONS.get(e.getKey())[0], e.getValue()));
        List<MlbStanding> standings = new ArrayList<>();
        divisions.forEach((divisionId, teams) -> {
            int[] leader = teams.getFirst().getValue();
            for (int i = 0; i < teams.size(); i++) {
                long teamId = teams.get(i).getKey();
                int[] wl = teams.get(i).getValue();
                long leagueId = SAMPLE_DIVISIONS.get(teamId)[0];
                int[] line = wildCardLine.get(leagueId);
                standings.add(new MlbStanding(leagueId, divisionId, new MlbStanding.TeamRecord(
                        new MlbTeam(teamId, null, null, null, null), wl[0], wl[1], String.valueOf(i + 1),
                        i == 0 ? "-" : gamesBack(leader, wl), i == 0 ? null : "1",
                        i == 0 ? null : (line == wl ? "-" : gamesBack(line, wl)))));
            }
        });
        return standings;
    }

    private static void count(Map<Long, int[]> record, Long teamId, boolean won) {
        record.computeIfAbsent(teamId, id -> new int[2])[won ? 0 : 1]++;
    }

    private static String gamesBack(int[] ahead, int[] team) {
        return String.format(java.util.Locale.ROOT, "%.1f", ((ahead[0] - team[0]) + (team[1] - ahead[1])) / 2.0);
    }

    /** 샘플 팀 타자의 지어낸 동료 수 */
    static final int MADE_UP_TEAMMATES = 8;

    /**
     * 샘플 팀 타자: 우리 선수의 그 시즌 그 팀 yearByYear 줄 + 지어낸 팀 동료(실제 기록이 아니다). 우리 선수 줄이 없으면 빈 목록
     * (시즌 전이거나 우리 선수가 그 팀에서 뛰지 않았다)
     */
    @Override
    public List<MlbSeasonSplit> getTeamHitting(long teamId, int season) {
        requestCount.incrementAndGet();
        List<MlbSeasonSplit> lines = new ArrayList<>(data.yearByYear().stream()
                .filter(s -> isOf(s, Group.HITTING) && String.valueOf(season).equals(s.season())
                        && s.team() != null && Objects.equals(s.team().id(), teamId))
                .toList());
        if (lines.isEmpty()) {
            return List.of();
        }
        for (int k = 0; k < MADE_UP_TEAMMATES; k++) {
            MlbPerson person = MlbPerson.of(9_900_000L + teamId * 100 + k, "Sample Teammate " + (k + 1), null);
            int games = 20 + (k * 37) % 140;
            MlbSeasonSplit.Stat stat = new MlbSeasonSplit.Stat(games * 4, null, null, null, null, null, games,
                    (k * 7) % 30, null, null, null, null, null, null, null, null, null, null, null, games * 4 / 5 - k,
                    null, (k * 5) % 25, null, null);
            lines.add(new MlbSeasonSplit(String.valueOf(season), 1, new MlbTeam(teamId, null, null, null, null),
                    person, null, stat));
        }
        return lines;
    }

    @Override
    public List<MlbScheduleGame> getSeasonSchedule(Collection<Long> teamIds, int season) {
        requestCount.incrementAndGet();
        return data.schedule().stream()
                .filter(g -> involves(g, teamIds))
                .filter(g -> String.valueOf(season).equals(g.season()))
                .toList();
    }

    @Override
    public List<MlbScheduleGame> getSchedule(Collection<Long> teamIds, LocalDate startDate, LocalDate endDate) {
        requestCount.incrementAndGet();
        return data.schedule().stream()
                .filter(g -> involves(g, teamIds))
                .filter(g -> within(g.officialDate(), startDate, endDate))
                .toList();
    }

    /** 샘플 일정(schedule)에 있는 경기와, 지어낸 마이너 경기(madeUpMinorLog)의 일정(madeUpMinorGame) */
    @Override
    public List<MlbScheduleGame> getGames(Collection<Long> gamePks) {
        requestCount.incrementAndGet();
        List<MlbScheduleGame> games = new ArrayList<>(data.schedule().stream()
                .filter(g -> gamePks.contains(g.gamePk()))
                .toList());
        List<Integer> seasons = gamePks.stream()
                .filter(pk -> pk != null && pk >= MADE_UP_GAME_PK_BASE)
                .map(pk -> 2000 + (int) ((pk - MADE_UP_GAME_PK_BASE) / 100_000_000L))
                .distinct()
                .toList();
        Map<Long, MlbScheduleGame> minors = new LinkedHashMap<>();
        for (int season : seasons) {
            data.minorGames().forEach((personId, counts) -> {
                MlbMinorGameLog log = madeUpMinorLog(personId, season, counts, minorTeamOf(personId));
                Stream.concat(log.hitting().stream(), log.pitching().stream())
                        .filter(split -> gamePks.contains(split.gamePk()))
                        .forEach(split -> minors.putIfAbsent(split.gamePk(), madeUpMinorGame(split)));
            });
        }
        games.addAll(minors.values());
        return games;
    }

    @Override
    public MlbBoxscore getBoxscore(long gamePk) {
        requestCount.incrementAndGet();
        return data.boxscores().get(gamePk);
    }

    /** 샘플 데이터에는 타석별 기록이 없다 */
    @Override
    public MlbPlayByPlay getPlayByPlay(long gamePk) {
        return null;
    }

    /** 샘플 데이터에는 영상이 없다 */
    @Override
    public MlbGameContent getGameContent(long gamePk) {
        return null;
    }

    @Override
    public MlbSeason getSeason(int season) {
        requestCount.incrementAndGet();
        return data.seasons().stream()
                .filter(s -> String.valueOf(season).equals(s.seasonId()))
                .findFirst()
                .orElse(null);
    }

    @Override
    public long requestCount() {
        return requestCount.get();
    }

    private static boolean involves(MlbScheduleGame game, Collection<Long> teamIds) {
        return game.teams() != null
                && (teamIds.contains(teamId(game.teams().away())) || teamIds.contains(teamId(game.teams().home())));
    }

    private static Long teamId(MlbScheduleGame.Side side) {
        return side == null || side.team() == null ? null : side.team().id();
    }

    private static boolean within(String date, LocalDate start, LocalDate end) {
        try {
            LocalDate day = LocalDate.parse(date);
            return !day.isBefore(start) && !day.isAfter(end);
        } catch (DateTimeParseException | NullPointerException e) {
            return false;
        }
    }

    private static Data read(JsonMapper jsonMapper) {
        try (InputStream in = new ClassPathResource(SAMPLE_PATH).getInputStream()) {
            return jsonMapper.readValue(in, Data.class).orEmpty();
        } catch (IOException e) {
            throw new UncheckedIOException("cannot read " + SAMPLE_PATH, e);
        }
    }

    /**
     * 샘플 데이터. 각 목록은 MLB 응답의 같은 이름 목록과 같은 모양이다.
     * schedule은 일정의 경기들, hittingLogs·pitchingLogs는 gameLog의 splits(선수 번호는 split.player.id),
     * boxscores는 gamePk → 박스스코어, minorGames는 선수 번호 → 그 시즌 마이너 출전 경기 수다(없으면 0경기).
     * 마이너 경기별 기록은 이 경기 수만큼 지어서 돌려주고(madeUpMinorLog), 그 경기 일정(시작 시각·점수)도 지어낸다(getGames).
     * seasons는 시즌 날짜(seasons/{year}의 seasons)다. 없는 해는 발표 전으로 본다(null).
     * yearByYear·sabermetrics는 시즌 합계·고급 지표 줄(MlbSeasonSplit)이고, split.player.id와 split.group으로 가른다.
     * 리그 전체 기록(getLeagueSeasonStats·getLeagueSabermetrics)은 이 줄에 지어낸 리그 선수를 더해 만든다.
     */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Data(
            List<MlbPerson> people,
            List<MlbTeam> teams,
            List<MlbTransaction> transactions,
            List<MlbScheduleGame> schedule,
            List<MlbGameLogSplit> hittingLogs,
            List<MlbGameLogSplit> pitchingLogs,
            Map<Long, MlbBoxscore> boxscores,
            Map<Long, MlbMinorGames> minorGames,
            List<MlbSeason> seasons,
            List<MlbSeasonSplit> yearByYear,
            List<MlbSeasonSplit> sabermetrics) {

        public static Data empty() {
            return new Data(null, null, null, null, null, null, null, null, null, null, null).orEmpty();
        }

        public Data withPeople(List<MlbPerson> people) {
            return new Data(people, teams, transactions, schedule, hittingLogs, pitchingLogs, boxscores, minorGames,
                    seasons, yearByYear, sabermetrics);
        }

        public Data withTeams(List<MlbTeam> teams) {
            return new Data(people, teams, transactions, schedule, hittingLogs, pitchingLogs, boxscores, minorGames,
                    seasons, yearByYear, sabermetrics);
        }

        public Data withTransactions(List<MlbTransaction> transactions) {
            return new Data(people, teams, transactions, schedule, hittingLogs, pitchingLogs, boxscores, minorGames,
                    seasons, yearByYear, sabermetrics);
        }

        public Data withSchedule(List<MlbScheduleGame> schedule) {
            return new Data(people, teams, transactions, schedule, hittingLogs, pitchingLogs, boxscores, minorGames,
                    seasons, yearByYear, sabermetrics);
        }

        public Data withHittingLogs(List<MlbGameLogSplit> hittingLogs) {
            return new Data(people, teams, transactions, schedule, hittingLogs, pitchingLogs, boxscores, minorGames,
                    seasons, yearByYear, sabermetrics);
        }

        public Data withBoxscores(Map<Long, MlbBoxscore> boxscores) {
            return new Data(people, teams, transactions, schedule, hittingLogs, pitchingLogs, boxscores, minorGames,
                    seasons, yearByYear, sabermetrics);
        }

        public Data withMinorGames(Map<Long, MlbMinorGames> minorGames) {
            return new Data(people, teams, transactions, schedule, hittingLogs, pitchingLogs, boxscores, minorGames,
                    seasons, yearByYear, sabermetrics);
        }

        public Data withSeasons(List<MlbSeason> seasons) {
            return new Data(people, teams, transactions, schedule, hittingLogs, pitchingLogs, boxscores, minorGames,
                    seasons, yearByYear, sabermetrics);
        }

        private Data orEmpty() {
            return new Data(orEmpty(people), orEmpty(teams), orEmpty(transactions), orEmpty(schedule),
                    orEmpty(hittingLogs), orEmpty(pitchingLogs), boxscores == null ? Map.of() : boxscores,
                    minorGames == null ? Map.of() : minorGames, orEmpty(seasons), orEmpty(yearByYear),
                    orEmpty(sabermetrics));
        }

        private static <T> List<T> orEmpty(List<T> list) {
            return list == null ? List.of() : list;
        }
    }
}
