package com.korleaguer.api.season;

import com.korleaguer.api.player.RosterMember;
import com.korleaguer.domain.Game;
import com.korleaguer.domain.GameRepository;
import com.korleaguer.domain.Level;
import com.korleaguer.domain.Player;
import com.korleaguer.domain.PlayerMove;
import com.korleaguer.domain.PlayerMoveRepository;
import com.korleaguer.domain.Team;
import com.korleaguer.domain.TeamHitter;
import com.korleaguer.domain.TeamHitterRepository;
import com.korleaguer.domain.TeamStanding;
import com.korleaguer.domain.TeamStandingRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** 선수 페이지 '팀' 칸(이슈 #575): 다음 경기, 최근 경기 결과, 팀을 옮긴 뒤 아직 안 뛴 선수, 칸이 없는 경우 */
class TeamSectionFinderTest {

    private static final Instant NOW = Instant.parse("2026-08-10T12:00:00Z");
    private static final long DETROIT = 116L;
    private static final long CLEVELAND = 114L;

    private final TeamStandingRepository standings = mock(TeamStandingRepository.class);
    private final TeamHitterRepository hitters = mock(TeamHitterRepository.class);
    private final GameRepository games = mock(GameRepository.class);
    private final PlayerMoveRepository moves = mock(PlayerMoveRepository.class);
    private final TeamSectionFinder finder = new TeamSectionFinder(standings, hitters, games, moves);

    private final Team detroit = team(DETROIT, "DET", "Detroit Tigers");
    private final Team cleveland = team(CLEVELAND, "CLE", "Cleveland Guardians");
    private Player kim;

    @BeforeEach
    void setUp() {
        kim = new Player("김하성");
        kim.update("Ha-Seong Kim", "SS", null, true);
        kim.changeMlbId(673490L);
        ReflectionTestUtils.setField(kim, "id", 3L);
        when(standings.findBySeasonAndMlbTeamId(anyInt(), any())).thenReturn(Optional.empty());
        when(games.findTeamGamesBetween(any(), any(), any())).thenReturn(List.of());
        when(moves.findNewestFirst(anyLong())).thenReturn(List.of());
    }

    @Test
    @DisplayName("다음 경기는 앞으로 첫 경기이고, 최근 경기 결과는 오래된 것부터 10개까지다")
    void nextGameAndLastTen() {
        // given: 12경기를 하루에 하나씩 치렀고(이기고 지기를 번갈아), 내일 홈 경기와 모레 원정 경기가 있다
        List<Game> around = new ArrayList<>();
        for (int i = 1; i <= 12; i++) {
            boolean won = i % 2 == 0;
            around.add(game(i, NOW.minus(Duration.ofDays(i)), detroit, cleveland, won ? 5 : 1, 3, "final"));
        }
        around.add(game(101, NOW.plus(Duration.ofDays(2)), cleveland, detroit, null, null, "preview"));
        around.add(game(100, NOW.plus(Duration.ofDays(1)), detroit, cleveland, null, null, "preview"));
        when(games.findTeamGamesBetween(any(), any(), any())).thenReturn(around);

        // when
        TeamSection section = finder.find(new RosterMember(kim, detroit, false), 2026, NOW);

        // then
        assertThat(section).isNotNull();
        assertThat(section.nextGame()).isNotNull();
        assertThat(section.nextGame().gamePk()).isEqualTo(100L);
        assertThat(section.nextGame().home()).isTrue();
        assertThat(section.nextGame().opponentKo()).isEqualTo("클리블랜드");
        // 최근 10경기: 10일 전 경기(승)부터 어제 경기(패)까지
        assertThat(section.lastTen()).containsExactly("W", "L", "W", "L", "W", "L", "W", "L", "W", "L");
    }

    @Test
    @DisplayName("다음 경기가 시각 미정이면 다음 경기에 시각 미정 표시를 단다")
    void nextGameCarriesStartTimeTbd() {
        // given: 내일 경기는 MLB가 시각을 정하지 않아 어림한 시각으로 저장돼 있다
        Game tbd = game(100, NOW.plus(Duration.ofDays(1)), detroit, cleveland, null, null, "scheduled");
        tbd.updateStartTimeTbd(true);
        when(games.findTeamGamesBetween(any(), any(), any())).thenReturn(List.of(tbd));

        // when
        TeamSection section = finder.find(new RosterMember(kim, detroit, false), 2026, NOW);

        // then
        assertThat(section).isNotNull();
        assertThat(section.nextGame()).isNotNull();
        assertThat(section.nextGame().startTimeTbd()).isTrue();
    }

    @Test
    @DisplayName("시각 미정 경기는 그날 한국 오전에도 아직 다음 경기다(서부 야간 경기가 시작하기 전에 어림한 시각이 지나지 않는다)")
    void tbdGameStaysNextThroughKoreanMorning() {
        // given: 미국 8월 10일 시각 미정 경기와 그다음 날 경기. 지금은 한국 8월 11일 10:30으로,
        // 미국 서부 야간 경기(한국 11시 무렵 시작)라면 아직 시작 전이다
        Instant koreanMorning = Instant.parse("2026-08-11T01:30:00Z");
        Game tbd = game(100, Game.assumedStartTime(LocalDate.of(2026, 8, 10)), detroit, cleveland, null, null,
                "scheduled");
        tbd.updateStartTimeTbd(true);
        Game following = game(101, Instant.parse("2026-08-11T23:10:00Z"), detroit, cleveland, null, null, "scheduled");
        when(games.findTeamGamesBetween(any(), any(), any())).thenReturn(List.of(tbd, following));

        // when
        TeamSection section = finder.find(new RosterMember(kim, detroit, false), 2026, koreanMorning);

        // then
        assertThat(section).isNotNull();
        assertThat(section.nextGame()).isNotNull();
        assertThat(section.nextGame().gamePk()).isEqualTo(100L);
    }

    @Test
    @DisplayName("마지막 경기가 닷새보다 오래됐으면(비시즌) 최근 경기 결과를 주지 않는다")
    void noLastTenInOffseason() {
        // given
        when(games.findTeamGamesBetween(any(), any(), any())).thenReturn(List.of(
                game(1, NOW.minus(Duration.ofDays(6)), detroit, cleveland, 5, 3, "final")));

        // when
        TeamSection section = finder.find(new RosterMember(kim, detroit, false), 2026, NOW);

        // then
        assertThat(section).isNotNull();
        assertThat(section.lastTen()).isEmpty();
        assertThat(section.nextGame()).isNull();
    }

    @Test
    @DisplayName("팀 기록에 아직 없는 선수는 순위 대신 이 팀으로 온 날과 방법을 준다")
    void joinedWhenNotYetPlayed() {
        // given: 디트로이트 타자 기록은 있는데 김하성은 없다. 이동 기록 최신순: 디트로이트 계약, 그 전에 애틀랜타 방출
        TeamHitter other = new TeamHitter(2026, DETROIT, 1L);
        other.update(new TeamHitter.Totals(100, 400, 100, 20, 5));
        when(hitters.findBySeasonAndMlbTeamId(2026, DETROIT)).thenReturn(List.of(other));
        when(moves.findNewestFirst(3L)).thenReturn(List.of(
                move(2, LocalDate.of(2025, 11, 27), "SFA", "Signed as Free Agent",
                        "Detroit Tigers signed free agent SS Ha-Seong Kim.", DETROIT),
                move(1, LocalDate.of(2025, 11, 3), "REL", "Released", "Atlanta Braves released SS Ha-Seong Kim.", 144L)));

        // when
        TeamSection section = finder.find(new RosterMember(kim, detroit, false), 2026, NOW);

        // then
        assertThat(section).isNotNull();
        assertThat(section.ranks()).isNull();
        assertThat(section.joined()).isEqualTo(new TeamSection.Joined(LocalDate.of(2025, 11, 27), "계약"));
    }

    @Test
    @DisplayName("소속이 끝났거나(FA) 소속이 없으면 팀 칸이 없다")
    void noSectionWithoutCurrentClub() {
        assertThat(finder.find(new RosterMember(kim, detroit, true), 2026, NOW)).isNull();
        assertThat(finder.find(new RosterMember(kim, null, false), 2026, NOW)).isNull();
    }

    @Test
    @DisplayName("팀 안 순위는 나보다 큰 값의 수 + 1이고 같은 값이면 같은 순위다")
    void ranksShareTies() {
        // given
        TeamHitter me = hitter(9L, 100, 120, 10, 3);
        List<TeamHitter> team = List.of(hitter(1L, 140, 150, 10, 3), me, hitter(2L, 90, 120, 25, 0));

        // when
        TeamSection.TeamRanks ranks = TeamSection.TeamRanks.of(team, 9L);

        // then
        assertThat(ranks).isNotNull();
        assertThat(ranks.hitters()).isEqualTo(3);
        assertThat(ranks.games()).isEqualTo(new TeamSection.Rank(100, 2));
        assertThat(ranks.hits()).isEqualTo(new TeamSection.Rank(120, 2));
        assertThat(ranks.homeRuns()).isEqualTo(new TeamSection.Rank(10, 2));
        assertThat(ranks.stolenBases()).isEqualTo(new TeamSection.Rank(3, 1));
    }

    private static Team team(long id, String abbreviation, String name) {
        Team team = new Team(id);
        team.update(abbreviation, name);
        return team;
    }

    private static Game game(long pk, Instant start, Team home, Team away, Integer homeScore, Integer awayScore,
                             String state) {
        Game game = new Game(pk);
        game.update(2026, "regular", start, home, away, homeScore, awayScore, state, null);
        return game;
    }

    private static TeamHitter hitter(long personId, int games, int hits, int homeRuns, int stolenBases) {
        TeamHitter hitter = new TeamHitter(2026, DETROIT, personId);
        hitter.update(new TeamHitter.Totals(games, games * 4, hits, homeRuns, stolenBases));
        return hitter;
    }

    private PlayerMove move(long id, LocalDate date, String code, String desc, String text, long toTeamId) {
        PlayerMove move = new PlayerMove(id, kim);
        move.update(kim, date, code, desc, text, null, null, null, toTeamId, null, Level.MLB);
        return move;
    }
}
