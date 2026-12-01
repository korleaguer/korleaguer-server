package com.korleaguer.api.season;

import com.korleaguer.api.player.RosterMember;
import com.korleaguer.domain.Player;
import com.korleaguer.domain.PlayerLeaguePosition;
import com.korleaguer.domain.PlayerLeaguePositionRepository;
import com.korleaguer.domain.PlayerRepository;
import com.korleaguer.domain.PlayerSeasonMetric;
import com.korleaguer.support.CommittedDbTest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 성적표의 'MLB 안 위치'(saber, 이슈 #179): 선수 화면과 같은 줄로 만든 같은 값, 선수 역할의 묶음만, 그 시즌 줄만.
 * 이정후·고우석 값은 운영 2026 값(선수 화면 saber)을 옮긴 것이고, 타자의 투수 줄과 2025 줄은 지어낸 값이다.
 * 못 읽을 때 위치만 빠지는 것은 실제 DB 조회를 실패시키는 SeasonReportReadFailuresTest가 본다.
 * <p>
 * 선수 이름은 겹치면 저장되지 않아(샘플 명단에 이정후·고우석이 있다) 테스트용 이름을 쓴다.
 * 줄을 실제 DB에 저장하고 운영 빈(SeasonReportFinder)으로 읽는다. 운영 코드가 새 트랜잭션(OptionalReads)에서 따로 읽어
 * 되돌리는 테스트 트랜잭션 안의 줄을 보지 못하므로, 커밋하는 DB(CommittedDbTest)에 넣고 앞뒤로 이 테스트의 선수와 줄을 지운다.
 */
@CommittedDbTest
class SeasonReportFinderSaberTest {

    private static final Instant NOW = Instant.parse("2026-11-17T11:00:00Z");
    private static final String HITTER = "타자 이정후 값";
    private static final String PITCHER = "투수 고우석 값";
    private static final String MINORS_HITTER = "마이너 타자";

    @Autowired
    private SeasonReportFinder finder;

    @Autowired
    private PlayerRepository players;

    @Autowired
    private PlayerLeaguePositionRepository positions;

    @BeforeEach
    @AfterEach
    void removeTestPlayers() {
        // 커밋하는 DB라 이 테스트가 넣은 선수와 그 줄을 앞뒤로 지운다(앞선 실행이 도중에 끊겼어도 남지 않게)
        for (String name : List.of(HITTER, PITCHER, MINORS_HITTER)) {
            players.findByNameKo(name).ifPresent(player -> {
                for (int season : List.of(2025, 2026)) {
                    positions.deleteAll(positions.findSeason(List.of(player.getId()), season));
                }
                players.delete(player);
            });
        }
    }

    @Test
    @DisplayName("MLB 안 위치는 선수의 타자·투수 역할에 맞는 그 시즌 기록에서만 가져온다")
    void eachPlayerGetsTheRowOfHisOwnRoleLikeThePlayerPage() {
        // given
        Player lee = player(HITTER, "Outfielder");
        Player go = player(PITCHER, "Pitcher");
        PlayerLeaguePosition leeHitting = hitting(lee, 2026, new PlayerLeaguePosition.Hitting(579, 101.8, 0.97, 1.25,
                0.68, -11.27, 465, 40, 59, 60, 20));
        // 타자에게 투수 줄도 있으면(야수 등판) 선수 화면처럼 역할(타자)의 줄만 쓴다
        pitching(lee, 2026, new PlayerLeaguePosition.Pitching(3, 0.0, 50.0, 0.0, 0.0, 0.0, 464, null, null, null, null));
        PlayerLeaguePosition goPitching = pitching(go, 2026, new PlayerLeaguePosition.Pitching(12, 216.1, 209.7, 22.7,
                9.1, -0.14, 464, null, null, null, null));
        // 지난 시즌 줄은 쓰지 않는다
        hitting(lee, 2025, new PlayerLeaguePosition.Hitting(150, 80.0, -0.2, -3.0, 0.1, -1.0, 460, 10, 12, 50, 40));

        // when
        Map<Long, PlayerSaber> sabers = finder.sabers(List.of(member(lee), member(go)), 2026);

        // then
        assertThat(sabers).containsOnlyKeys(lee.getId(), go.getId());
        assertThat(sabers.get(lee.getId())).isEqualTo(PlayerSaber.of(leeHitting));
        PlayerSaber.Hitter hitter = (PlayerSaber.Hitter) sabers.get(lee.getId());
        assertThat(hitter.wrcPlus()).isEqualTo(101.8);
        assertThat(hitter.percentiles()).isEqualTo(new PlayerSaber.HitterPercentiles(40, 59, 60, 20));
        // 고우석 메이저 4이닝: 값은 있고 위치는 10이닝 미만이라 줄에 없다(선수 화면과 같다)
        PlayerSaber.Pitcher pitcher = (PlayerSaber.Pitcher) sabers.get(go.getId());
        assertThat(pitcher).isEqualTo(PlayerSaber.of(goPitching));
        assertThat(pitcher.eraMinus()).isEqualTo(216.1);
        assertThat(pitcher.inningsOuts()).isEqualTo(12);
        assertThat(pitcher.percentiles()).isNull();
    }

    @Test
    @DisplayName("MLB 기록이 비어 있으면 그 선수의 MLB 안 위치가 없다")
    void playersWithoutAnMlbRecordHaveNoSaber() {
        // given
        Player bae = player(MINORS_HITTER, "Outfielder");
        // 그날 리그 기록에 없으면(마이너에만 있음) 줄은 '받았음' 표시로 남고 값은 비어 있다
        hitting(bae, 2026, null);
        // 같이 읽는 선수는 값이 있다(읽기가 실패해 모두 빠진 것과 가른다)
        Player lee = player(HITTER, "Outfielder");
        hitting(lee, 2026, new PlayerLeaguePosition.Hitting(579, 101.8, 0.97, 1.25, 0.68, -11.27, 465, 40, 59, 60, 20));

        // when // then
        assertThat(finder.sabers(List.of(member(bae), member(lee)), 2026)).containsOnlyKeys(lee.getId());
    }

    private Player player(String name, String position) {
        Player player = new Player(name);
        player.update(null, position, null, true);
        return players.save(player);
    }

    private static RosterMember member(Player player) {
        return new RosterMember(player, null, false);
    }

    private PlayerLeaguePosition hitting(Player player, int season, PlayerLeaguePosition.Hitting values) {
        PlayerLeaguePosition row = new PlayerLeaguePosition(player, season, PlayerSeasonMetric.Group.HITTING);
        row.update(values, NOW);
        return positions.save(row);
    }

    private PlayerLeaguePosition pitching(Player player, int season, PlayerLeaguePosition.Pitching values) {
        PlayerLeaguePosition row = new PlayerLeaguePosition(player, season, PlayerSeasonMetric.Group.PITCHING);
        row.update(values, NOW);
        return positions.save(row);
    }
}
