package com.korleaguer.ingest;

import com.korleaguer.client.MlbApiException;
import com.korleaguer.client.MlbBlockedException;
import com.korleaguer.client.MlbBoxscore;
import com.korleaguer.client.MlbGameContent;
import com.korleaguer.client.MlbGameLogSplit;
import com.korleaguer.client.MlbPlayByPlay;
import com.korleaguer.client.MlbScheduleGame;
import com.korleaguer.client.MlbTeam;
import com.korleaguer.client.SampleMlbClient;
import com.korleaguer.domain.GameDetail;
import com.korleaguer.domain.IngestLog;
import com.korleaguer.domain.IngestLogRepository;
import com.korleaguer.domain.IngestStatus;
import com.korleaguer.domain.PlayTrack;
import com.korleaguer.domain.PlayerGameDetail;
import com.korleaguer.domain.PlayerGameDetailRepository;
import com.korleaguer.domain.PlayerGameTrack;
import com.korleaguer.domain.PlayerGameTrackRepository;
import com.korleaguer.support.MutableClock;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.core.io.ClassPathResource;
import org.springframework.test.context.ActiveProfiles;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.io.InputStream;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.LongStream;

import static com.korleaguer.client.MlbFixtures.batting;
import static com.korleaguer.client.MlbFixtures.boxscore;
import static com.korleaguer.client.MlbFixtures.game;
import static com.korleaguer.client.MlbFixtures.hitter;
import static com.korleaguer.client.MlbFixtures.hittingStat;
import static com.korleaguer.client.MlbFixtures.team;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * 경기 상세 수집(이슈 #229): 경기당 MLB 요청 수, 같은 경기 두 선수, 실행당 상한, 실패한 경기 건너뛰기, 굳은 상세는 다시 받지 않기,
 * 박스스코어를 받는 경기(진행 중·끝남)에서 같이 받기. 상세를 저장할 때 타석마다 들어온 공 기록도 함께 저장하기(이슈 #598).
 * 김하성(ATL)·이정후(NYM으로 둔다) 두 명. 끝난 경기 7001~7012(7/1~7/12, 김하성은 모두, 이정후는 7012만)와 8/10 경기 7020.
 * 타석별 기록은 이정후 실제 응답(playbyplay-823898.json, 4타석)을 모든 경기에 쓴다.
 */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:game-detail-ingest-test;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
        "roster.baseball[0].name-ko=김하성",
        "roster.baseball[0].mlb-id=673490",
        "roster.baseball[1].name-ko=이정후",
        "roster.baseball[1].mlb-id=808982"
})
@ActiveProfiles("test")
class GameDetailIngestTest {

    private static final MlbTeam ATL = team(144, "Atlanta Braves");
    private static final MlbTeam NYM = team(121, "New York Mets");
    private static final long KIM = 1;
    private static final long LEE = 2;
    private static final long BROKEN_GAME = 7010;
    private static final Instant START = Instant.parse("2026-08-10T18:00:00Z");

    @Autowired
    private IngestService ingestService;

    @Autowired
    private DetailClient client;

    @Autowired
    private MutableClock clock;

    @Autowired
    private PlayerGameDetailRepository details;

    @Autowired
    private PlayerGameTrackRepository trackRows;

    @Autowired
    private IngestLogRepository ingestLogs;

    private final JsonMapper json = JsonMapper.builder().build();

    /** 타석별 기록·영상 목록을 물은 경기를 적어 두고, 실패·거절을 흉내 내는 클라이언트 */
    static class DetailClient extends GameIngestTest.SwitchableClient {

        private static final JsonMapper JSON = JsonMapper.builder().build();

        final List<Long> playByPlayAsked = new ArrayList<>();
        final List<Long> contentAsked = new ArrayList<>();
        final Set<Long> broken = new HashSet<>(Set.of(BROKEN_GAME));
        /** MLB에 타석별 기록이 없는 경기(404 → null) */
        final Set<Long> missing = new HashSet<>();
        /** garbled 경기가 예외를 던지기 직전에 한 번 돌린다(받는 사이 DB가 바뀐 경우를 만든다). 돌리고 나면 비운다 */
        Runnable beforeGarbled;
        /** 받는 중에 MLB 오류(MlbApiException)가 아닌 예외가 나는 경기. 응답을 읽거나 공 기록을 만들다 나는 예상 못 한 오류를 대신한다 */
        final Set<Long> garbled = new HashSet<>();
        volatile boolean blocked;
        /** 요청 간격을 기다리다 서버가 내려가며 끊긴 경우(RateLimiter처럼 인터럽트 표시를 다시 세우고 던진다) */
        volatile boolean interrupting;

        DetailClient(SampleMlbClient.Data data) {
            super(data);
        }

        @Override
        public MlbPlayByPlay getPlayByPlay(long gamePk) {
            requests++;
            playByPlayAsked.add(gamePk);
            if (interrupting) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("interrupted while waiting: test");
            }
            if (blocked) {
                throw new MlbBlockedException("MLB refused: test", null);
            }
            if (broken.contains(gamePk)) {
                throw new MlbApiException("MLB request failed: test", null);
            }
            if (missing.contains(gamePk)) {
                return null;
            }
            if (garbled.contains(gamePk)) {
                if (beforeGarbled != null) {
                    Runnable once = beforeGarbled;
                    beforeGarbled = null;
                    once.run();
                }
                throw new IllegalStateException("unexpected response shape: test");
            }
            return read("playbyplay-823898.json", MlbPlayByPlay.class);
        }

        @Override
        public MlbGameContent getGameContent(long gamePk) {
            requests++;
            contentAsked.add(gamePk);
            return read("content-823898.json", MlbGameContent.class);
        }

        void forget() {
            playByPlayAsked.clear();
            contentAsked.clear();
        }

        private static <T> T read(String name, Class<T> type) {
            try (InputStream in = new ClassPathResource("mlb/" + name).getInputStream()) {
                return JSON.readValue(in, type);
            } catch (IOException e) {
                throw new IllegalStateException(e);
            }
        }
    }

    @TestConfiguration
    static class Scenario {

        @Bean
        @Primary
        MutableClock mutableClock() {
            return new MutableClock(START);
        }

        @Bean
        @Primary
        DetailClient detailClient() {
            return new DetailClient(data(scheduled7020(), Map.of()));
        }
    }

    @Test
    @DisplayName("경기 상세를 한 번에 10경기까지 받고 다 받은 것은 다시 받지 않는다")
    void detailsAreIngestedAFewGamesPerRunOncePerGameAndKeptOnceComplete() {
        // when // then
        // 앱 시작 때 따라잡기: 최근 경기부터 10경기(7012~7003)만 받는다. 경기마다 타석별 기록 1번 + 영상 목록 1번.
        // 7012는 우리 선수가 둘이지만 한 번만 묻는다. 7010은 MLB 오류라 건너뛴다(영상 목록도 묻지 않는다).
        assertThat(IngestService.DETAIL_GAMES_PER_RUN).isEqualTo(10);
        assertThat(client.playByPlayAsked).containsExactlyElementsOf(descending(7012, 7003));
        assertThat(client.contentAsked).containsExactlyElementsOf(
                descending(7012, 7003).stream().filter(pk -> pk != BROKEN_GAME).toList());
        assertThat(lastLog().getMessage()).contains("경기 상세 10개(경기 9개)");
        assertThat(saved(KIM, 7012).isComplete()).isTrue();
        assertThat(saved(LEE, 7012).isComplete()).isTrue();
        // 선수마다 자기 타석만: 이정후 4타석 + 그가 나온 하이라이트 1개, 김하성은 이 응답에 타석이 없다
        assertThat(detail(LEE, 7012).plays()).hasSize(4);
        assertThat(detail(LEE, 7012).highlights()).hasSize(1);
        assertThat(detail(LEE, 7012).clips()).isTrue();
        assertThat(detail(KIM, 7012).available()).isTrue();
        assertThat(detail(KIM, 7012).plays()).isEmpty();
        // 실패한 7010에는 '받아 봤음'(굳지 않은 없음)을 남긴다: RETRY_AFTER 동안 다시 묻지 않는다
        assertThat(saved(KIM, BROKEN_GAME).isComplete()).isFalse();
        assertThat(detail(KIM, BROKEN_GAME).available()).isFalse();
        assertThat(details.findByPlayerIdAndGamePk(KIM, 7002)).isEmpty();
        assertThat(details.count()).isEqualTo(11);
        // 상세를 저장한 그 타석별 기록에서 공 기록도 함께 둔다(MLB 요청은 위에서 센 그대로다).
        // 이정후는 네 타석 모두, 열쇠는 상세 타석의 공 번호다. 타석이 없는 김하성은 빈 줄, 받다 실패한 7010은 줄이 없다
        assertThat(tracks(LEE, 7012).keySet()).containsExactlyElementsOf(
                detail(LEE, 7012).plays().stream().map(GameDetail.GamePlay::playId).toList());
        assertThat(tracks(LEE, 7012).values()).extracting(t -> t.pitches().size()).containsExactly(5, 3, 7, 4);
        assertThat(tracks(KIM, 7012)).isEmpty();
        assertThat(trackRows.findByPlayerIdAndGamePk(KIM, BROKEN_GAME)).isEmpty();
        assertThat(trackRows.count()).isEqualTo(10);
        // 저장된 상세 JSON의 타석에는 공 기록을 넣지 않고 빈 자리도 쓰지 않는다(상세 한 줄은 길이 한도가 있다)
        assertThat(saved(LEE, 7012).getPayload()).doesNotContain("track");
        assertThat(detail(LEE, 7012).plays()).hasSize(4).allMatch(p -> p.track() == null);

        // given
        // MLB가 거절하면(403/429) 그 실행을 멈춘다
        client.forget();
        client.blocked = true;

        // when
        IngestLog blocked = ingestService.catchUp(false);

        // then
        assertThat(blocked.getStatus()).isEqualTo(IngestStatus.BLOCKED);
        assertThat(client.playByPlayAsked).containsExactly(7002L);

        // given
        client.blocked = false;

        // 다음 실행: 남은 7002·7001. 굳은 상세(7012 등)와 방금 실패한 7010(RETRY_AFTER 전)은 다시 받지 않는다.
        // 7001은 MLB에 타석별 기록이 없다(404): 영상 목록을 묻지 않고, 오래된 경기라 '없음'으로 굳혀 다시 묻지 않는다
        client.forget();
        client.broken.clear();
        client.missing.add(7001L);

        // when
        IngestLog second = ingestService.catchUp(false);

        // then
        assertThat(client.playByPlayAsked).containsExactly(7002L, 7001L);
        assertThat(client.contentAsked).containsExactly(7002L);
        assertThat(second.getMessage()).contains("경기 상세 1개(경기 1개)");
        assertThat(saved(KIM, 7001).isComplete()).isTrue();
        assertThat(detail(KIM, 7001).available()).isFalse();
        assertThat(details.count()).isEqualTo(13);
        // '없음'으로 굳힐 때 빈 공 기록 줄도 남긴다. 줄이 없으면 지난 경기 공 기록 채우기가 같은 실행에서 7001을 한 번 더 묻는다
        assertThat(trackRows.findByPlayerIdAndGamePk(KIM, 7001).orElseThrow().getPayload())
                .isEqualTo(PlayerGameTrack.NO_TRACKS);

        // given
        // 다 받은 뒤에는 MLB를 부르지 않는다
        client.forget();
        long requests = client.requestCount();

        // when
        ingestService.catchUp(false);

        // then
        assertThat(client.requestCount()).isEqualTo(requests);

        // given
        // 8/10 23:40Z: 7020 진행 중 → 박스스코어를 받을 때마다 상세도 갱신한다(굳히지 않는다).
        // 진행 중에는 타석별 기록만 받고 영상 목록은 묻지 않는다(경기당 요청 1번)
        clock.set(Instant.parse("2026-08-10T23:40:00Z"));
        client.use(data(live7020(), Map.of(7020L, box(2, 1, 1, 0))));

        // when
        IngestLog live = ingestService.catchUp(true);

        // then
        assertThat(client.playByPlayAsked).containsExactly(7020L);
        assertThat(client.contentAsked).isEmpty();
        assertThat(live.getMessage()).contains("박스스코어 1개, 경기 상세 1개");
        assertThat(saved(KIM, 7020).isComplete()).isFalse();
        assertThat(detail(KIM, 7020).highlights()).isEmpty();
        // 진행 중 경기도 상세와 함께 공 기록 줄을 둔다
        assertThat(trackRows.findByPlayerIdAndGamePk(KIM, 7020)).isPresent();

        // when
        ingestService.catchUp(true);

        // then
        assertThat(client.playByPlayAsked).containsExactly(7020L, 7020L);
        assertThat(client.contentAsked).isEmpty();

        // given
        // 받은 타석별 기록을 읽다가 예상 못 한 오류가 나도(MLB 오류가 아닌 예외) 수집은 끝까지 돈다.
        // 박스스코어는 저장하고 이 경기의 상세만 다음 수집으로 미룬다
        client.garbled.add(7020L);

        // when
        IngestLog garbled = ingestService.catchUp(true);

        // then
        assertThat(garbled.getStatus()).isEqualTo(IngestStatus.SUCCESS);
        assertThat(garbled.getMessage()).contains("박스스코어 1개").doesNotContain("경기 상세");
        assertThat(client.playByPlayAsked).containsExactly(7020L, 7020L, 7020L);
        client.garbled.clear();

        // given
        // 8/11 02:30Z: 7020이 끝남 → 박스스코어와 같이 한 번 더 받지만 시작 하루가 안 지나 굳히지 않는다.
        // 같은 실행의 채우기 단계는 굳힐 때가 아닌 상세를 또 받지 않는다.
        // 실패했던 7010은 RETRY_AFTER(6시간)가 지나 이번 채우기에서 다시 받아 굳힌다
        client.forget();
        clock.set(Instant.parse("2026-08-11T02:30:00Z"));
        client.use(data(final7020(), Map.of(7020L, box(4, 2, 3, 5))));

        // when
        ingestService.catchUp(true);

        // then
        assertThat(client.playByPlayAsked).containsExactly(7020L, 7010L);
        assertThat(client.contentAsked).containsExactly(7020L, 7010L);
        assertThat(saved(KIM, 7020).isComplete()).isFalse();
        assertThat(saved(KIM, BROKEN_GAME).isComplete()).isTrue();
        assertThat(detail(KIM, BROKEN_GAME).available()).isTrue();

        // given
        // 경기 갱신이 없는 실행(채우기만)도 아직 받지 않는다
        client.forget();
        clock.set(Instant.parse("2026-08-11T05:00:00Z"));

        // when
        ingestService.catchUp(false);

        // then
        assertThat(client.playByPlayAsked).isEmpty();

        // given
        // 8/12 00:00Z(시작 하루 뒤): 채우기 단계가 굳힐 때가 된 상세를 다시 받아 굳힌다
        clock.set(Instant.parse("2026-08-12T00:00:00Z"));

        // when
        IngestLog filled = ingestService.catchUp(false);

        // then
        assertThat(client.playByPlayAsked).containsExactly(7020L);
        assertThat(client.contentAsked).containsExactly(7020L);
        assertThat(filled.getMessage()).contains("경기 상세 1개(경기 1개)");
        assertThat(saved(KIM, 7020).isComplete()).isTrue();

        // given
        // 8/13 00:00Z: 끝난 경기 재확인으로 박스스코어는 다시 받지만(3일까지 하루 한 번) 굳은 상세는 다시 받지 않는다
        client.forget();
        client.takeBoxscoresAsked();
        clock.set(Instant.parse("2026-08-13T00:00:00Z"));

        // when
        ingestService.catchUp(true);

        // then
        assertThat(client.takeBoxscoresAsked()).containsExactly(7020L);
        assertThat(client.playByPlayAsked).isEmpty();
        assertThat(client.contentAsked).isEmpty();
    }

    private IngestLog lastLog() {
        return ingestLogs.findAll().getLast();
    }

    private PlayerGameDetail saved(long playerId, long gamePk) {
        return details.findByPlayerIdAndGamePk(playerId, gamePk).orElseThrow();
    }

    private GameDetail detail(long playerId, long gamePk) {
        return json.readValue(saved(playerId, gamePk).getPayload(), GameDetail.class);
    }

    private Map<String, PlayTrack> tracks(long playerId, long gamePk) {
        return json.readValue(trackRows.findByPlayerIdAndGamePk(playerId, gamePk).orElseThrow().getPayload(),
                new TypeReference<>() {
                });
    }

    private static List<Long> descending(long from, long to) {
        return LongStream.rangeClosed(to, from).map(pk -> from + to - pk).boxed().toList();
    }

    // 7001(7/1)~7012(7/12): 끝난 지 오래된 경기
    private static List<MlbScheduleGame> pastGames() {
        return LongStream.rangeClosed(1, 12)
                .mapToObj(day -> game(7000 + day, NYM, ATL, String.format("2026-07-%02dT23:10:00Z", day), "R"))
                .toList();
    }

    static MlbScheduleGame scheduled7020() {
        return game(7020, NYM, ATL, "2026-08-10T23:10:00Z", "R", "Preview", "S", "Scheduled", null, null);
    }

    private static MlbScheduleGame live7020() {
        return game(7020, NYM, ATL, "2026-08-10T23:10:00Z", "R", "Live", "I", "In Progress", 1, 0);
    }

    private static MlbScheduleGame final7020() {
        return game(7020, NYM, ATL, "2026-08-10T23:10:00Z", "R", "Final", "F", "Final", 3, 5);
    }

    private static MlbBoxscore box(int atBats, int hits, int awayRuns, int homeRuns) {
        return boxscore(NYM, ATL, true, 673490, "600", hittingStat(atBats, hits), null, List.of(1L), awayRuns,
                homeRuns);
    }

    static SampleMlbClient.Data data(MlbScheduleGame game7020, Map<Long, MlbBoxscore> boxscores) {
        List<MlbScheduleGame> past = pastGames();
        List<MlbScheduleGame> schedule = new ArrayList<>(past);
        schedule.add(game7020);
        List<MlbGameLogSplit> logs = new ArrayList<>(past.stream().map(g -> batting(673490, ATL, g, 3, 1)).toList());
        logs.add(batting(808982, NYM, past.getLast(), 4, 1));
        return SampleMlbClient.Data.empty()
                .withPeople(List.of(hitter(673490, "Ha-Seong Kim", ATL), hitter(808982, "Jung Hoo Lee", NYM)))
                .withSchedule(schedule)
                .withHittingLogs(logs)
                .withBoxscores(boxscores);
    }
}
