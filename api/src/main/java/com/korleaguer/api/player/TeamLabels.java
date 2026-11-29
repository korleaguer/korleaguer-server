package com.korleaguer.api.player;

import com.korleaguer.domain.Team;
import com.korleaguer.support.MlbTeams;
import com.korleaguer.support.TeamNames;
import org.jspecify.annotations.Nullable;

/** 응답에 넣을 팀 표시값. 팀이 없으면(소속 없음, 받기 전) null */
public final class TeamLabels {

    private TeamLabels() {
    }

    public static String korean(Team team) {
        return team == null ? null : TeamNames.korean(team.getAbbreviation(), team.getNameEn());
    }

    public static String abbreviation(Team team) {
        return team == null ? null : team.getAbbreviation();
    }

    public static String english(Team team) {
        return team == null ? null : team.getNameEn();
    }

    /** MLB 팀 번호와 이름(시즌별 기록 등). MLB 30개 구단이면 한글 이름, 아니면(마이너 팀 등) 받은 이름 그대로 */
    public static String mlbTeam(Long mlbTeamId, String name) {
        String abbreviation = MlbTeams.abbreviation(mlbTeamId);
        return abbreviation == null ? name : TeamNames.korean(abbreviation, name);
    }

    /**
     * 이동 기록(선수 화면 moves)의 팀 이름. MLB 30개 구단이면 한글 이름(미네소타), 아니면 마이너 팀의 한국어 지명과 단계
     * (귀넷(트리플A), 주피터(싱글A), MinorTeamNames.moveName, 이슈 #183·#191). 표에 없는 팀(도미니칸 서머 리그·국가대표
     * 등)은 받은 이름 그대로다.
     * 이동 기록에는 MLB 팀 번호가 있어(player_move) 이름이 아니라 번호로 찾는다
     */
    public static String moveTeam(Long mlbTeamId, String name, MinorTeamNames minorTeams) {
        return MlbTeams.abbreviation(mlbTeamId) != null ? mlbTeam(mlbTeamId, name)
                : minorTeams.moveName(mlbTeamId, name);
    }

    /**
     * moveTeam의 팀 이름과 단계 이름을 따로 준다: 귀넷(트리플A)이면 "귀넷"과 "트리플A", MLB 구단과 단계를 모르는 팀은 단계가
     * null이다. 팀과 단계를 따로 쓰는 곳(연표 띠)이 moveTeam이 만든 글자를 다시 쪼개지 않게 한다
     */
    public static MovePlace movePlace(Long mlbTeamId, String name, MinorTeamNames minorTeams) {
        if (MlbTeams.abbreviation(mlbTeamId) != null) {
            return new MovePlace(mlbTeam(mlbTeamId, name), null);
        }
        String teamKo = minorTeams.name(mlbTeamId, null, name);
        return new MovePlace(teamKo, teamKo == null ? null : minorTeams.levelKo(mlbTeamId));
    }

    /** 이동 기록 팀의 이름과 단계 이름. 모르면 각각 null */
    public record MovePlace(@Nullable String teamKo, @Nullable String levelKo) {
    }
}
