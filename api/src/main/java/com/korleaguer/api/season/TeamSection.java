package com.korleaguer.api.season;

import com.korleaguer.api.player.TeamLabels;
import com.korleaguer.domain.Game;
import com.korleaguer.domain.TeamHitter;
import com.korleaguer.domain.TeamStanding;
import com.korleaguer.support.MlbTeams;
import io.swagger.v3.oas.annotations.media.ArraySchema;
import io.swagger.v3.oas.annotations.media.Schema;
import org.jspecify.annotations.Nullable;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.ToIntFunction;

/**
 * 선수 페이지 '팀' 칸(이슈 #573): 지금 소속 MLB 구단과 그 시즌 순위, 그 팀 타자 중 이 선수의 순위, 다음 경기.
 * 값은 수집(ingest.TeamSeasonRefresher)이 받아 둔 순위표·팀 타자 기록과 경기 표에서 온다.
 * <ul>
 *   <li>season: 순위·팀 안 순위의 시즌(지금 시즌. 비시즌이면 끝난 시즌)</li>
 *   <li>standing: 그 시즌 이 팀 순위. 아직 받지 않았으면 null</li>
 *   <li>ranks: 이 팀 타자 중 이 선수의 경기·안타·홈런·도루 순위. 투수, 팀 기록을 아직 받지 않음, 이 팀에서 뛴 기록이 없음이면 null</li>
 *   <li>joined: 팀 기록은 있는데 이 선수가 없을 때(팀을 옮긴 뒤 아직 안 뛰었다), 이 팀으로 온 가장 최근 계약·트레이드·웨이버
 *       클레임. 없으면 null</li>
 *   <li>nextGame: 이 팀의 앞으로 첫 경기(다음 시즌 개막전일 수 있다, nextGame.season으로 가른다). 저장된 것이 없으면 null</li>
 *   <li>lastTen: 시즌 중일 때 이 팀의 최근 끝난 경기 결과(오래된 것부터 10개까지, W 승·L 패·T 무). 가장 최근 끝난 경기가
 *       IN_SEASON_DAYS일보다 오래됐으면(비시즌) 빈 목록</li>
 *   <li>division: 같은 지구 팀들의 순위(순위 순). standing이 없으면 빈 목록</li>
 * </ul>
 */
public record TeamSection(
        long teamId,
        String teamKo,
        String teamAbbr,
        int season,
        @Nullable Standing standing,
        @Nullable TeamRanks ranks,
        @Nullable Joined joined,
        @Nullable NextGame nextGame,
        @ArraySchema(schema = @Schema(allowableValues = {"W", "L", "T"})) List<String> lastTen,
        List<DivisionRow> division) {

    /** 마지막으로 끝난 경기가 이 날 수 안이면 시즌 중으로 보고 최근 경기 결과를 준다 */
    public static final int IN_SEASON_DAYS = 5;
    /** 최근 경기 결과 수 */
    public static final int LAST_GAMES = 10;

    private static final Map<Long, String> DIVISIONS = Map.of(
            200L, "아메리칸리그 서부", 201L, "아메리칸리그 동부", 202L, "아메리칸리그 중부",
            203L, "내셔널리그 서부", 204L, "내셔널리그 동부", 205L, "내셔널리그 중부");

    /**
     * 이 팀의 시즌 순위. gamesBack은 지구 1위와 경기 차(1위는 0). wildCardGamesBack은 와일드카드 마지막 자리와 경기 차로
     * 뒤지면 양수, 앞서면 음수다. 지구 1위는 와일드카드 순위가 없어 wildCardRank·wildCardGamesBack이 null이다.
     * divisionKo는 '내셔널리그 서부'처럼 쓰고, 모르는 지구면 null이다.
     */
    public record Standing(int wins, int losses, @Nullable String divisionKo, @Nullable Integer divisionRank,
                           double gamesBack, @Nullable Integer wildCardRank, @Nullable Double wildCardGamesBack) {

        static Standing of(TeamStanding row) {
            return new Standing(row.getWins(), row.getLosses(), DIVISIONS.get(row.getDivisionId()),
                    row.getDivisionRank(), row.getGamesBack(), row.getWildCardRank(), row.getWildCardGamesBack());
        }
    }

    /** 팀 타자(타석이 있는 선수) hitters명 중 이 선수의 순위. 같은 값이면 같은 순위다(공동) */
    public record TeamRanks(int hitters, Rank games, Rank hits, Rank homeRuns, Rank stolenBases) {

        /** 팀 타자 줄에서 personId(MLB 선수 번호)의 순위. 그 선수가 없으면 null */
        static @Nullable TeamRanks of(List<TeamHitter> hitters, long personId) {
            TeamHitter me = hitters.stream().filter(h -> h.getPersonId() == personId).findFirst().orElse(null);
            if (me == null) {
                return null;
            }
            return new TeamRanks(hitters.size(), Rank.of(hitters, me, TeamHitter::getGames),
                    Rank.of(hitters, me, TeamHitter::getHits), Rank.of(hitters, me, TeamHitter::getHomeRuns),
                    Rank.of(hitters, me, TeamHitter::getStolenBases));
        }
    }

    /** 값과 팀 안 순위(1부터, 나보다 큰 값을 가진 선수 수 + 1) */
    public record Rank(int value, int rank) {

        static Rank of(List<TeamHitter> hitters, TeamHitter me, ToIntFunction<TeamHitter> value) {
            int mine = value.applyAsInt(me);
            int ahead = (int) hitters.stream().filter(h -> value.applyAsInt(h) > mine).count();
            return new Rank(mine, ahead + 1);
        }
    }

    /** 이 팀으로 온 날과 방법(계약·트레이드·웨이버 클레임) */
    public record Joined(LocalDate date, String kindKo) {
    }

    /**
     * 다음 경기. season이 TeamSection.season보다 크면 다음 시즌 개막전이다. home은 이 팀의 홈 경기인지.
     * startTimeTbd면 MLB가 시각을 아직 정하지 않아 startTime은 어림한 시각(공식 날짜 다음 날 한국 12:00)이다(이슈 #586)
     */
    public record NextGame(long gamePk, int season, Instant startTime, long opponentId, @Nullable String opponentKo,
                           @Nullable String opponentAbbr, boolean home, boolean startTimeTbd) {

        public static NextGame of(Game game, long teamId) {
            boolean home = game.getHomeTeam().getMlbTeamId() == teamId;
            long opponentId = (home ? game.getAwayTeam() : game.getHomeTeam()).getMlbTeamId();
            return new NextGame(game.getGamePk(), game.getSeason(), game.getStartTimeUtc(), opponentId,
                    TeamLabels.mlbTeam(opponentId, null), MlbTeams.abbreviation(opponentId), home,
                    game.isStartTimeTbd());
        }
    }

    /** 지구 순위표 한 줄. mine은 이 선수 팀인지 */
    public record DivisionRow(@Nullable Integer rank, long teamId, @Nullable String teamKo, @Nullable String teamAbbr,
                              int wins, int losses, double gamesBack, boolean mine) {
    }

    /** 지구 팀들의 순위표(순위 순, 순위가 없으면 승이 많은 순) */
    static List<DivisionRow> division(List<TeamStanding> rows, long teamId) {
        return rows.stream()
                .sorted(Comparator.comparing(TeamStanding::getDivisionRank, Comparator.nullsLast(Comparator.naturalOrder()))
                        .thenComparing(Comparator.comparingInt(TeamStanding::getWins).reversed()))
                .map(r -> new DivisionRow(r.getDivisionRank(), r.getMlbTeamId(), TeamLabels.mlbTeam(r.getMlbTeamId(), null),
                        MlbTeams.abbreviation(r.getMlbTeamId()), r.getWins(), r.getLosses(), r.getGamesBack(),
                        r.getMlbTeamId() == teamId))
                .toList();
    }

    /**
     * 최근 끝난 경기 결과(오래된 것부터). finals는 이 팀의 끝난 경기를 최근 것부터 준 목록이다.
     * 가장 최근 경기가 now보다 IN_SEASON_DAYS일 넘게 전이면 비시즌으로 보고 빈 목록이다.
     */
    static List<String> lastTen(List<Game> finals, long teamId, Instant now) {
        if (finals.isEmpty() || finals.getFirst().getStartTimeUtc()
                .isBefore(now.minus(Duration.ofDays(IN_SEASON_DAYS)))) {
            return List.of();
        }
        return finals.stream()
                .limit(LAST_GAMES)
                .map(game -> result(game, teamId))
                .filter(Objects::nonNull)
                .toList()
                .reversed();
    }

    private static @Nullable String result(Game game, long teamId) {
        if (game.getHomeScore() == null || game.getAwayScore() == null) {
            return null;
        }
        boolean home = game.getHomeTeam().getMlbTeamId() == teamId;
        int mine = home ? game.getHomeScore() : game.getAwayScore();
        int theirs = home ? game.getAwayScore() : game.getHomeScore();
        return mine > theirs ? "W" : mine < theirs ? "L" : "T";
    }
}
