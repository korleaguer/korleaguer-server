package com.korleaguer.ingest;

import com.korleaguer.client.MlbApiException;
import com.korleaguer.client.MlbBoxscore;
import com.korleaguer.client.MlbGameLogSplit;
import com.korleaguer.client.MlbScheduleGame;
import com.korleaguer.domain.Appearance;
import com.korleaguer.domain.AppearanceRepository;
import com.korleaguer.domain.IngestStatus;
import com.korleaguer.domain.Player;
import com.korleaguer.domain.PlayerRepository;
import com.korleaguer.domain.PlayerSeasonRepository;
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
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/** 지난 시즌 수집(PastSeasonRefresher)에서 MLB 요청이 실패하거나 빈 답이 올 때. 명단과 경기는 PastSeasonIngestTest와 같다 */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:past-season-failure-test;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
        "korleaguer.season=",
        "korleaguer.data-source=mlb",
        "roster.baseball[0].name-ko=이정후",
        "roster.baseball[0].mlb-id=808982"
})
@ActiveProfiles("test")
class PastSeasonFailureTest {

    private static final long POSTSEASON_2025 = 2502;

    @Autowired
    private IngestService ingestService;

    @Autowired
    private FlakyClient client;

    @Autowired
    private MutableClock clock;

    @Autowired
    private PlayerRepository players;

    @Autowired
    private PlayerSeasonRepository playerSeasons;

    @Autowired
    private AppearanceRepository appearances;

    static class FlakyClient extends PastSeasonIngestTest.PastClient {

        final Set<Integer> brokenSchedules = new HashSet<>();
        final Set<Integer> emptyGameLogs = new HashSet<>();
        final Set<Long> brokenBoxscores = new HashSet<>();

        @Override
        public List<MlbGameLogSplit> getGameLog(long personId, Group group, int season) {
            List<MlbGameLogSplit> logs = super.getGameLog(personId, group, season);
            return emptyGameLogs.contains(season) ? List.of() : logs;
        }

        @Override
        public List<MlbScheduleGame> getSeasonSchedule(Collection<Long> teamIds, int season) {
            if (brokenSchedules.contains(season)) {
                throw new MlbApiException("MLB request failed: test", null);
            }
            return super.getSeasonSchedule(teamIds, season);
        }

        @Override
        public MlbBoxscore getBoxscore(long gamePk) {
            MlbBoxscore box = super.getBoxscore(gamePk);
            if (brokenBoxscores.contains(gamePk)) {
                throw new MlbApiException("MLB request failed: test", null);
            }
            return box;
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
        FlakyClient flakyClient() {
            return new FlakyClient();
        }
    }

    @Test
    @DisplayName("한 시즌을 받지 못해도 수집은 끝까지 돌고 더 오래된 시즌으로 넘어가며, 못 받은 것은 다음 날 다시 받는다")
    void failedSeasonsAreSkippedForTheDayAndRetriedLater() {
        // given
        client.brokenSchedules.add(2025);
        client.emptyGameLogs.add(2019);

        // when // then
        assertThat(ingestService.catchUp(false).getStatus()).isEqualTo(IngestStatus.SUCCESS);
        assertThat(client.takeGameLogSeasons()).containsExactly(2026, 2025);

        ingestService.catchUp(false);
        assertThat(client.takeGameLogSeasons()).containsExactly(2019);

        ingestService.catchUp(false);
        assertThat(client.takeGameLogSeasons()).isEmpty();
        long lee = players.findByMlbIdIsNotNull().getFirst().getId();
        assertThat(playerSeasons.exists(lee, 2025)).isFalse();
        assertThat(playerSeasons.exists(lee, 2019)).isFalse();

        // given
        // 다음 날 시즌은 정상으로 오지만 포스트시즌 박스스코어는 아직 실패한다
        client.brokenSchedules.clear();
        client.emptyGameLogs.clear();
        client.brokenBoxscores.add(POSTSEASON_2025);
        clock.set(Instant.parse("2026-12-24T03:00:00Z"));

        // when
        ingestService.catchUp(false);
        ingestService.catchUp(false);

        // then
        assertThat(client.takeGameLogSeasons()).containsExactly(2025, 2019);
        assertThat(postseasonPlayers()).isEmpty();

        // when
        client.takeBoxscoresAsked();
        ingestService.catchUp(false);
        ingestService.catchUp(false);

        // then
        // 하루에 한 번만 다시 묻는다
        assertThat(client.takeBoxscoresAsked()).containsExactly(POSTSEASON_2025);

        // when
        client.brokenBoxscores.clear();
        clock.set(Instant.parse("2026-12-25T03:00:00Z"));
        ingestService.catchUp(false);

        // then
        assertThat(postseasonPlayers()).containsExactly(lee);

        // given
        // 이미 굳은 그 경기에 뛴 다른 선수가 명단에 들어온다
        Player newcomer = new Player("새선수");
        newcomer.changeMlbId(PastSeasonIngestTest.NEWCOMER);
        long newcomerId = players.save(newcomer).getId();
        client.use(PastSeasonIngestTest.data(PastSeasonIngestTest.NEWCOMER));
        client.brokenBoxscores.add(POSTSEASON_2025);

        // when
        // 시즌은 받았지만 그 경기 박스스코어가 실패하고, 다음 날 다시 받는다
        ingestService.catchUp(false);
        assertThat(playerSeasons.exists(newcomerId, 2025)).isTrue();
        client.brokenBoxscores.clear();
        ingestService.catchUp(false);
        clock.set(Instant.parse("2026-12-26T03:00:00Z"));
        ingestService.catchUp(false);

        // then
        assertThat(postseasonPlayers()).containsExactlyInAnyOrder(lee, newcomerId);
    }

    private List<Long> postseasonPlayers() {
        List<Long> all = players.findAll().stream().map(Player::getId).toList();
        return appearances.findByPlayersAndGames(all, List.of(POSTSEASON_2025)).stream()
                .map(Appearance::getPlayer)
                .map(Player::getId)
                .toList();
    }
}
