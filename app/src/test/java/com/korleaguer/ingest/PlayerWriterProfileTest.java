package com.korleaguer.ingest;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.korleaguer.client.MlbPerson;
import com.korleaguer.client.MlbScheduleGame;
import com.korleaguer.client.MlbTeam;
import com.korleaguer.domain.Affiliation;
import com.korleaguer.domain.AffiliationRepository;
import com.korleaguer.domain.AppearanceRepository;
import com.korleaguer.domain.GameRepository;
import com.korleaguer.domain.Player;
import com.korleaguer.domain.PlayerRepository;
import com.korleaguer.domain.PlayerSeasonRepository;
import com.korleaguer.domain.Team;
import com.korleaguer.domain.TeamRepository;
import com.korleaguer.support.CommittedDbTest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import static com.korleaguer.client.MlbFixtures.batting;
import static com.korleaguer.client.MlbFixtures.game;
import static com.korleaguer.client.MlbFixtures.team;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * MLB 선수 정보(people)를 선수 프로필과 지금 소속으로 저장한다. 저장한 뒤 DB에서 다시 읽어 본다(저장을 되돌리지 않는다).
 * 함께 쓰는 DB에는 샘플 수집이 남긴 선수·팀이 있어, 표를 통째로 비우지 않고 이 클래스가 만든 시험 선수·소속·경기 줄과
 * 이 클래스가 처음 만든 팀 줄만 앞뒤로 지운다.
 */
@CommittedDbTest
class PlayerWriterProfileTest {

    private static final String NAME = "프로필시험선수";
    private static final long GAME_PK = 990501L;
    private static final LocalDate TODAY = LocalDate.of(2026, 11, 10);
    private static final Instant NOW = Instant.parse("2026-11-10T03:00:00Z");
    /** 탬파베이. 샘플 데이터에 없는 구단이라 마이너 팀 선수를 저장할 때 팀 줄이 새로 생긴다 */
    private static final long TAMPA_BAY = 139L;
    /** 이 클래스의 저장이 만들 수 있는 팀(샌프란시스코, 탬파베이, 샌디에이고, 애틀랜타, 뉴욕 메츠) */
    private static final List<Long> TEAM_IDS = List.of(137L, TAMPA_BAY, 135L, 144L, 121L);

    @Autowired
    private PlayerWriter writer;

    @Autowired
    private GameWriter gameWriter;

    @Autowired
    private PlayerRepository players;

    @Autowired
    private TeamRepository teams;

    @Autowired
    private AffiliationRepository affiliations;

    @Autowired
    private AppearanceRepository appearances;

    @Autowired
    private GameRepository games;

    @Autowired
    private PlayerSeasonRepository playerSeasons;

    private Player player;
    private Set<Long> teamsBefore;

    private final Logger writerLog = (Logger) LoggerFactory.getLogger(PlayerWriter.class);
    private final ListAppender<ILoggingEvent> logs = new ListAppender<>();

    @BeforeEach
    void setUp() {
        players.findByNameKo(NAME).ifPresent(this::removeTestRows);
        teamsBefore = existingTeams();
        player = players.save(new Player(NAME));
        logs.start();
        writerLog.addAppender(logs);
    }

    @AfterEach
    void tearDown() {
        writerLog.detachAppender(logs);
        if (player != null) {
            removeTestRows(player);
        }
        Set<Long> created = existingTeams();
        created.removeAll(teamsBefore);
        teams.deleteAllById(created);
    }

    @Test
    @DisplayName("선수 정보를 받으면 프로필과 지금 팀 이름이 경고 없이 저장된다")
    void profileFieldsAreSaved() {
        // when
        save(person("1998-08-20", team(137, "San Francisco Giants")));

        // then
        Player saved = reload();
        assertThat(saved.getNameEn()).isEqualTo("Jung Hoo Lee");
        assertThat(saved.getPosition()).isEqualTo("Right Fielder"); // MLB 약어 RF → 영어 이름
        assertThat(saved.getBirthPlace()).isEqualTo("Seoul, Republic of Korea");
        assertThat(saved.getBirthDate()).isEqualTo(LocalDate.of(1998, 8, 20));
        assertThat(saved.getHeight()).isEqualTo("6' 0\"");
        assertThat(saved.getWeight()).isEqualTo("196");
        assertThat(saved.getBatsThrows()).isEqualTo("Left/Right");
        assertThat(saved.getJersey()).isEqualTo("51");
        assertThat(saved.getDebutYear()).isEqualTo(2024);
        assertThat(saved.getAge()).isEqualTo(28);
        assertThat(saved.getLevelTeamName()).isEqualTo("San Francisco Giants");
        assertThat(logs.list).noneMatch(event -> event.getLevel() == Level.WARN);
    }

    @Test
    @DisplayName("마이너 팀 선수는 그 팀의 메이저 구단을 소속으로 저장한다")
    void minorLeagueTeamMeansItsMlbClub() {
        // given
        // 구단 줄이 아직 없다: 저장이 구단 줄을 만들고 약어를 채워야 한다
        assertThat(teams.findById(TAMPA_BAY)).isEmpty();

        // when
        save(person("1998-08-20", new MlbTeam(234L, "Durham Bulls", null, null, TAMPA_BAY)));

        // then
        Affiliation saved = affiliations.findByPlayer(player).orElseThrow();
        assertThat(saved.getTeam().getMlbTeamId()).isEqualTo(TAMPA_BAY);
        assertThat(saved.isEnded()).isFalse();
        assertThat(teams.findById(TAMPA_BAY).orElseThrow().getAbbreviation()).isEqualTo("TB");
        assertThat(reload().getLevelTeamName()).isEqualTo("Durham Bulls");
    }

    @Test
    @DisplayName("팀이 없어지면 마지막 소속을 지우지 않고 끝난 날을 남긴다")
    void noTeamKeepsLastTeamAsEnded() {
        // given
        // FA가 되어도 소속 줄을 지우지 않는다. 끝난 날만 남기고 팀(마지막 소속)은 그대로 둔다.
        Affiliation current = affiliations.save(new Affiliation(player, savedTeam(137L), TODAY.minusDays(30)));

        // when
        save(person("1998-08-20", null));

        // then
        Affiliation kept = affiliations.findByPlayer(player).orElseThrow();
        assertThat(kept.getId()).isEqualTo(current.getId());
        assertThat(kept.isEnded()).isTrue();
        assertThat(kept.getEndDate()).isEqualTo(TODAY);
        assertThat(kept.getTeam().getMlbTeamId()).isEqualTo(137L);
        assertThat(reload().getLevelTeamName()).isNull();
    }

    @Test
    @DisplayName("새 팀이 생기면 끝난 소속을 새 팀의 지금 소속으로 다시 쓴다")
    void teamAgainReopensEndedAffiliation() {
        // given
        // FA였다가 다른 구단과 계약하면 같은 줄이 다시 지금 소속이 된다(선수마다 한 줄).
        Affiliation ended = new Affiliation(player, savedTeam(137L), TODAY.minusDays(30));
        ended.end(TODAY.minusDays(3));
        ended = affiliations.save(ended);

        // when
        save(person("1998-08-20", team(135, "San Diego Padres")));

        // then
        Affiliation reopened = affiliations.findByPlayer(player).orElseThrow();
        assertThat(reopened.getId()).isEqualTo(ended.getId());
        assertThat(reopened.isEnded()).isFalse();
        assertThat(reopened.getTeam().getMlbTeamId()).isEqualTo(135L);
    }

    @Test
    @DisplayName("팀도 소속 기록도 없으면 마지막으로 뛴 팀을 끝난 소속으로 남긴다")
    void noTeamAndNoAffiliationKeepsLastPlayedTeam() {
        // given
        // 소속 줄이 없는데(처음부터 FA 등) 뛴 기록이 있으면 마지막으로 뛴 경기의 팀을 끝난 소속으로 남긴다.
        MlbTeam atlanta = team(144, "Atlanta Braves");
        MlbScheduleGame played = game(GAME_PK, team(121, "New York Mets"), atlanta, "2026-08-09T23:10:00Z", "R");
        gameWriter.saveSeason(2026, List.of(played),
                List.of(new GameWriter.PlayerLogs(player.getId(), List.of(batting(1L, atlanta, played, 4, 2)), List.of())),
                NOW);

        // when
        save(person("1998-08-20", null));

        // then
        Affiliation kept = affiliations.findByPlayer(player).orElseThrow();
        assertThat(kept.getTeam().getMlbTeamId()).isEqualTo(144L);
        assertThat(kept.getEndDate()).isEqualTo(TODAY);
    }

    @Test
    @DisplayName("읽을 수 없는 생년월일은 비워 두고 경고를 한 번 남긴다")
    void unreadableBirthDateIsLeftEmptyWithOneWarning() {
        // when
        save(person("sometime in 1998", null));

        // then
        Player saved = reload();
        assertThat(saved.getBirthDate()).isNull();
        assertThat(saved.getHeight()).isEqualTo("6' 0\"");
        assertThat(logs.list).filteredOn(event -> event.getLevel() == Level.WARN).singleElement().satisfies(event ->
                assertThat(event.getFormattedMessage()).contains(NAME).contains("sometime in 1998"));
    }

    @Test
    @DisplayName("생년월일이 없으면 경고 없이 비워 둔다")
    void missingBirthDateIsLeftEmptyWithoutWarning() {
        // when
        save(person(null, null));

        // then
        assertThat(reload().getBirthDate()).isNull();
        assertThat(logs.list).noneMatch(event -> event.getLevel() == Level.WARN);
    }

    private void save(MlbPerson person) {
        writer.savePlayer(player.getId(), person, null, NOW, List.of(), Map.of(), TODAY);
    }

    /** DB에 저장된 시험 선수를 다시 읽는다 */
    private Player reload() {
        return players.findById(player.getId()).orElseThrow();
    }

    /** 소속 준비에 쓸 팀 줄. 없으면 만든다(처음 만든 팀은 tearDown이 지운다) */
    private Team savedTeam(long mlbTeamId) {
        return teams.findById(mlbTeamId).orElseGet(() -> teams.save(new Team(mlbTeamId)));
    }

    private Set<Long> existingTeams() {
        return teams.findAllById(TEAM_IDS).stream().map(Team::getMlbTeamId).collect(Collectors.toSet());
    }

    /** 시험 선수의 소속·출전·시즌 받음 표시·시험 경기 줄과 선수 줄을 지운다 */
    private void removeTestRows(Player target) {
        affiliations.findByPlayer(target).ifPresent(affiliations::delete);
        playerSeasons.find(target.getId(), 2026).ifPresent(playerSeasons::delete);
        appearances.deleteAll(appearances.findByPlayersAndGames(List.of(target.getId()), List.of(GAME_PK)));
        games.deleteById(GAME_PK);
        players.delete(target);
    }

    private static MlbPerson person(String birthDate, MlbTeam currentTeam) {
        return new MlbPerson(808982L, "Jung Hoo Lee", "51", birthDate, 28, "Seoul", null, "Republic of Korea",
                "6' 0\"", 196, true, new MlbPerson.Position("9", "Outfielder", "Outfielder", "RF"),
                new MlbPerson.Hand("L", "Left"), new MlbPerson.Hand("R", "Right"), "2024-03-28", currentTeam);
    }
}
