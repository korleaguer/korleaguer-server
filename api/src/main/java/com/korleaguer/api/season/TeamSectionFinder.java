package com.korleaguer.api.season;

import com.korleaguer.api.player.MoveKind;
import com.korleaguer.api.player.MoveLabels;
import com.korleaguer.api.player.RosterMember;
import com.korleaguer.api.player.TeamLabels;
import com.korleaguer.domain.Game;
import com.korleaguer.domain.PlayerMove;
import com.korleaguer.domain.PlayerMoveRepository;
import com.korleaguer.domain.Role;
import com.korleaguer.domain.Team;
import com.korleaguer.domain.TeamHitter;
import com.korleaguer.domain.TeamHitterRepository;
import com.korleaguer.domain.TeamStanding;
import com.korleaguer.domain.TeamStandingRepository;
import com.korleaguer.domain.GameRepository;
import com.korleaguer.support.MlbTeams;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Set;

/**
 * 선수 페이지 '팀' 칸(TeamSection, 이슈 #575)을 DB에서 만든다. 값은 수집(TeamSeasonRefresher, #573)이 받아 둔 것이다.
 * 소속이 없거나 끝났거나(FA·국내 복귀) MLB 구단이 아니면 칸이 없다(null).
 */
@Component
public class TeamSectionFinder {

    /** 다음 경기를 찾는 기간. 비시즌에는 다음 시즌 개막전까지 넉넉히 본다 */
    static final Duration NEXT_GAME_WINDOW = Duration.ofDays(200);
    /** 최근 끝난 경기를 찾는 기간 */
    static final Duration RECENT_WINDOW = Duration.ofDays(30);
    private static final Set<String> NOT_UPCOMING = Set.of("final", "postponed", "canceled");
    /** 이 팀으로 온 이동으로 보는 종류 */
    private static final Set<MoveKind> JOINS = Set.of(MoveKind.TRADED, MoveKind.SIGNED_FREE_AGENT, MoveKind.SIGNED,
            MoveKind.CLAIMED);

    private final TeamStandingRepository standings;
    private final TeamHitterRepository hitters;
    private final GameRepository games;
    private final PlayerMoveRepository moves;

    public TeamSectionFinder(TeamStandingRepository standings, TeamHitterRepository hitters, GameRepository games,
                             PlayerMoveRepository moves) {
        this.standings = standings;
        this.hitters = hitters;
        this.games = games;
        this.moves = moves;
    }

    public @Nullable TeamSection find(RosterMember member, int season, Instant now) {
        Team team = member.team();
        if (team == null || member.teamEnded() || !MlbTeams.isClub(team.getMlbTeamId())) {
            return null;
        }
        long teamId = team.getMlbTeamId();
        TeamStanding mine = standings.findBySeasonAndMlbTeamId(season, teamId).orElse(null);
        List<TeamSection.DivisionRow> division = mine == null || mine.getDivisionId() == null ? List.of()
                : TeamSection.division(standings.findBySeasonAndDivisionId(season, mine.getDivisionId()), teamId);

        TeamSection.TeamRanks ranks = null;
        TeamSection.Joined joined = null;
        if (member.player().role() != Role.PITCHER) {
            List<TeamHitter> teamHitters = hitters.findBySeasonAndMlbTeamId(season, teamId);
            Long personId = member.player().getMlbId();
            ranks = personId == null ? null : TeamSection.TeamRanks.of(teamHitters, personId);
            if (ranks == null && !teamHitters.isEmpty()) {
                joined = joined(member.player().getId(), teamId);
            }
        }

        List<Game> around = games.findTeamGamesBetween(List.of(teamId), now.minus(RECENT_WINDOW),
                now.plus(NEXT_GAME_WINDOW));
        TeamSection.NextGame next = around.stream()
                .filter(g -> !g.getStartTimeUtc().isBefore(now) && !NOT_UPCOMING.contains(g.getStatusState()))
                .min(Comparator.comparing(Game::getStartTimeUtc))
                .map(g -> TeamSection.NextGame.of(g, teamId))
                .orElse(null);
        List<Game> finals = around.stream()
                .filter(g -> "final".equals(g.getStatusState()) && !g.getStartTimeUtc().isAfter(now))
                .sorted(Comparator.comparing(Game::getStartTimeUtc).reversed())
                .toList();

        return new TeamSection(teamId, TeamLabels.korean(team), TeamLabels.abbreviation(team), season,
                mine == null ? null : TeamSection.Standing.of(mine), ranks, joined, next,
                TeamSection.lastTen(finals, teamId, now), division);
    }

    // 이 팀으로 온 가장 최근 트레이드·계약·웨이버 클레임
    private TeamSection.@Nullable Joined joined(long playerId, long teamId) {
        for (PlayerMove move : moves.findNewestFirst(playerId)) {
            if (move.getToTeamId() == null || move.getToTeamId() != teamId) {
                continue;
            }
            MoveKind kind = MoveLabels.kind(move.getTypeCode(), move.getTypeDesc(), move.getDescription());
            if (kind != null && JOINS.contains(kind)) {
                String name = MoveLabels.korean(move.getTypeCode(), move.getTypeDesc(), move.getDescription());
                return new TeamSection.Joined(move.getMoveDate(), name == null ? "계약" : name);
            }
        }
        return null;
    }
}
