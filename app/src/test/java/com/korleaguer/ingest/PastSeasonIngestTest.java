package com.korleaguer.ingest;

import com.korleaguer.api.screen.PlayerTimelineService;
import com.korleaguer.api.screen.VideosResponse;
import com.korleaguer.api.screen.VideosService;
import com.korleaguer.client.MlbBoxscore;
import com.korleaguer.client.MlbGameLogSplit;
import com.korleaguer.client.MlbPerson;
import com.korleaguer.client.MlbResponses;
import com.korleaguer.client.MlbScheduleGame;
import com.korleaguer.client.MlbSeasonSplit;
import com.korleaguer.client.MlbTeam;
import com.korleaguer.client.SampleMlbClient;
import com.korleaguer.domain.AppearanceRepository;
import com.korleaguer.domain.GameRepository;
import com.korleaguer.domain.Player;
import com.korleaguer.domain.PlayerRepository;
import com.korleaguer.domain.PlayerSeasonRepository;
import com.korleaguer.domain.TeamRepository;
import com.korleaguer.support.MutableClock;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.test.context.ActiveProfiles;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static com.korleaguer.client.MlbFixtures.batting;
import static com.korleaguer.client.MlbFixtures.boxscore;
import static com.korleaguer.client.MlbFixtures.game;
import static com.korleaguer.client.MlbFixtures.hitter;
import static com.korleaguer.client.MlbFixtures.hittingStat;
import static com.korleaguer.client.MlbFixtures.team;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * 지난 시즌 수집(PastSeasonRefresher, 이슈 #594)과 그것을 쓰는 영상 목록. 시즌은 날짜로 정하고(MLB 모드) 클라이언트만 가짜다.
 * 이정후 한 명: 2026은 애틀랜타(지금 팀), 2024·2019·2018은 샌디에이고에서 뛴 것으로 둔다. 2023은 줄만 있고 출전이 없다.
 * 영상 목록 응답은 모든 경기에 이정후 하이라이트 하나를 준다(GameDetailIngestTest.DetailClient).
 */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:past-season-ingest-test;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
        "korleaguer.season=",
        "korleaguer.data-source=mlb",
        "roster.baseball[0].name-ko=이정후",
        "roster.baseball[0].mlb-id=808982"
})
@ActiveProfiles("test")
class PastSeasonIngestTest {

    private static final long LEE = 808982;
    /** 나중에 명단에 들어오는 선수(PastSeasonFailureTest) */
    static final long NEWCOMER = 700001;
    private static final MlbTeam ATL = team(144, "Atlanta Braves");
    private static final MlbTeam SD = team(135, "San Diego Padres");
    private static final MlbTeam CLE = team(114, "Cleveland Guardians");
    /** 2021 시즌까지 쓰던 이름. MLB는 지난 시즌 일정에 그해 이름을 준다 */
    private static final MlbTeam CLE_THEN = team(114, "Cleveland Indians");

    private static final MlbScheduleGame THIS_SEASON = game(2601, CLE, ATL, "2026-09-20T23:10:00Z", "R");
    private static final MlbScheduleGame REGULAR_2024 = game(2401, CLE_THEN, SD, "2024-08-01T23:10:00Z", "R");
    private static final MlbScheduleGame POSTSEASON_2024 = game(2402, CLE_THEN, SD, "2024-10-06T23:10:00Z", "D");
    /** 지금 팀의 2024 경기. 그해 이정후는 이 팀에서 뛰지 않았다 */
    private static final MlbScheduleGame CURRENT_TEAM_2024 = game(2403, CLE_THEN, ATL, "2024-08-02T23:10:00Z", "R");
    private static final MlbScheduleGame REGULAR_2019 = game(1901, CLE_THEN, SD, "2019-08-01T23:10:00Z", "R");
    private static final MlbScheduleGame REGULAR_2018 = game(1801, CLE_THEN, SD, "2018-08-01T23:10:00Z", "R");

    @Autowired
    private IngestService ingestService;

    @Autowired
    private VideosService videosService;

    @Autowired
    private PlayerTimelineService timelines;

    @Autowired
    private PastClient client;

    @Autowired
    private MutableClock clock;

    @Autowired
    private PlayerRepository players;

    @Autowired
    private PlayerSeasonRepository playerSeasons;

    @Autowired
    private GameRepository games;

    @Autowired
    private AppearanceRepository appearances;

    @Autowired
    private TeamRepository teams;

    /** 물은 시즌 기록(gameLog)의 시즌도 적어 둔다 */
    static class PastClient extends GameDetailIngestTest.DetailClient {

        final List<Integer> gameLogSeasons = new ArrayList<>();

        PastClient() {
            super(data(LEE));
        }

        @Override
        public List<MlbGameLogSplit> getGameLog(long personId, Group group, int season) {
            if (group == Group.HITTING) {
                gameLogSeasons.add(season);
            }
            return super.getGameLog(personId, group, season);
        }

        @Override
        public List<MlbSeasonSplit> getYearByYear(long personId, Group group) {
            requests++;
            return group == Group.HITTING
                    ? List.of(played(2018, 1), played(2019, 1), played(2023, 0), played(2024, 1), played(2026, 1))
                    : List.of();
        }

        List<Integer> takeGameLogSeasons() {
            List<Integer> asked = List.copyOf(gameLogSeasons);
            gameLogSeasons.clear();
            return asked;
        }
    }

    @TestConfiguration
    static class Scenario {

        @Bean
        @Primary
        MutableClock mutableClock() {
            return new MutableClock(Instant.parse("2026-12-23T03:00:00Z"));
        }

        @Bean
        @Primary
        PastClient pastClient() {
            return new PastClient();
        }
    }

    @Test
    @DisplayName("뛴 지난 시즌을 2019년까지 한 번에 하나씩 받아 영상 목록에 넣고, 개막일에도 목록이 비지 않는다")
    void bringsPastSeasonsOneByOneIntoTheVideoList() {
        // when
        ingestService.catchUp(false);

        // then
        Player lee = players.findByMlbIdIsNotNull().getFirst();
        // 이번 시즌과 가장 최근 지난 시즌(2024)만 받는다. 출전이 없는 2023은 묻지 않는다
        assertThat(client.takeGameLogSeasons()).containsExactly(2026, 2024);
        assertThat(playerSeasons.exists(lee.getId(), 2024)).isTrue();
        assertThat(playerSeasons.exists(lee.getId(), 2019)).isFalse();

        // when
        ingestService.catchUp(false);

        // then
        assertThat(client.takeGameLogSeasons()).containsExactly(2019);

        // when
        ingestService.catchUp(false);
        ingestService.catchUp(false);

        // then
        // 2018은 영상에 선수 번호가 없어 받지 않는다. 다 받은 뒤에는 다시 묻지 않는다
        assertThat(client.takeGameLogSeasons()).isEmpty();
        assertThat(appearances.findAllSeasons(List.of(lee.getId()), List.of("regular", "postseason")))
                .extracting(a -> a.getGame().getGamePk())
                .containsExactlyInAnyOrder(2601L, 2401L, 2402L, 1901L);
        // 지금 팀의 그해 경기는 받지 않고, 그해 팀 이름으로 지금 이름을 덮지 않는다
        assertThat(games.findById(2403L)).isEmpty();
        assertThat(teams.findById(114L).orElseThrow().getNameEn()).isEqualTo("Cleveland Guardians");
        // 박스스코어는 이번 시즌 선발·교체(2601)와 기록이 박스스코어에만 있는 지난 포스트시즌(2402)만 받는다
        assertThat(client.takeBoxscoresAsked()).containsExactlyInAnyOrder(2601L, 2402L);
        // 이동·마이너 기록이 없는 지난 시즌은 연표에서 고를 수 없다
        assertThat(timelines.timeline(2026).seasons()).containsExactly(2026);
        assertThat(videoGames()).containsExactly(2601L, 2402L, 2401L, 1901L);

        // given
        // 개막일(미국 동부 2027-03-25 12:00). 새 시즌 경기는 아직 없다
        clock.set(Instant.parse("2027-03-25T16:00:00Z"));

        // when
        ingestService.catchUp(false);

        // then
        assertThat(videosService.find().season()).isEqualTo(2027);
        assertThat(videoGames()).containsExactly(2601L, 2402L, 2401L, 1901L);
    }

    private List<Long> videoGames() {
        return videosService.find().videos().stream()
                .map((VideosResponse.Video v) -> v.game().gameId())
                .toList();
    }

    private static MlbSeasonSplit played(int season, int games) {
        return new MlbSeasonSplit(String.valueOf(season), null, SD, MlbPerson.of(LEE, null, null),
                new MlbResponses.GroupRef("hitting"),
                new MlbSeasonSplit.Stat(4 * games, null, null, null, null, null, games, 0, 0, 0, null, null, null, null,
                        null, null, null, null, null));
    }

    /** 한 선수(mlbId)의 시즌 기록과 2024 포스트시즌 박스스코어 */
    static SampleMlbClient.Data data(long mlbId) {
        MlbBoxscore box = boxscore(CLE_THEN, SD, true, mlbId, "600", hittingStat(4, 1), null, List.of(1L), 1, 3);
        return SampleMlbClient.Data.empty()
                .withPeople(List.of(hitter(mlbId, "Jung Hoo Lee", ATL)))
                .withSchedule(List.of(THIS_SEASON, REGULAR_2024, POSTSEASON_2024, CURRENT_TEAM_2024, REGULAR_2019,
                        REGULAR_2018))
                .withHittingLogs(List.of(batting(mlbId, ATL, THIS_SEASON, 3, 1), batting(mlbId, SD, REGULAR_2024, 3, 1),
                        batting(mlbId, SD, REGULAR_2019, 3, 1), batting(mlbId, SD, REGULAR_2018, 3, 1)))
                .withBoxscores(Map.of(2402L, box));
    }
}
