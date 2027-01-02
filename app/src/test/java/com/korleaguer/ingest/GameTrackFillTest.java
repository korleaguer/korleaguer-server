package com.korleaguer.ingest;

import com.korleaguer.client.MlbBlockedException;
import com.korleaguer.domain.AppearanceRepository;
import com.korleaguer.domain.IngestLog;
import com.korleaguer.domain.MinorGameLogRepository;
import com.korleaguer.domain.MlbAsk;
import com.korleaguer.domain.MlbAskRepository;
import com.korleaguer.domain.PlayTrack;
import com.korleaguer.domain.PlayerGameDetail;
import com.korleaguer.domain.PlayerGameDetailRepository;
import com.korleaguer.domain.PlayerGameTrack;
import com.korleaguer.domain.PlayerGameTrackRepository;
import com.korleaguer.domain.PlayerRepository;
import com.korleaguer.ingest.GameDetailIngestTest.DetailClient;
import com.korleaguer.support.MutableClock;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.AdditionalAnswers.delegatesTo;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;

/**
 * 지난 경기의 공 기록 채우기(이슈 #601): 공 기록을 저장하기 전에 받아 굳은 상세에는 공 기록 줄이 없다. 그 경기의 타석별 기록만 다시 받아
 * 공 기록 줄을 만들고 상세는 건드리지 않는다.
 * 선수·경기는 GameDetailIngestTest와 같다(김하성은 7001~7012 모두, 이정후는 7012만). 테스트마다 상세를 모두 받아 굳혀 두고
 * (앱 시작 때 받다 실패한 7010만 굳지 않은 채 남는다) 공 기록 줄을 모두 지워 '예전에 받은 상세'로 만든 뒤 시작한다.
 * 같은 준비를 쓰는 새 경기 상세 받기(fill)의 예상 못 한 오류 처리(이슈 #610)도 여기서 본다.
 */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:game-track-fill-test;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
        "roster.baseball[0].name-ko=김하성",
        "roster.baseball[0].mlb-id=673490",
        "roster.baseball[1].name-ko=이정후",
        "roster.baseball[1].mlb-id=808982"
})
@ActiveProfiles("test")
// 이 설정의 컨텍스트는 이 클래스만 쓴다. 끝나면 내려놓아 테스트 전체의 메모리를 늘리지 않는다
@DirtiesContext
class GameTrackFillTest {

    private static final long KIM = 1;
    private static final long LEE = 2;
    private static final Instant START = Instant.parse("2026-08-10T18:00:00Z");

    @Autowired
    private GameDetailIngest gameDetailIngest;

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
    private MlbAskRepository asks;

    @Autowired
    private AppearanceRepository appearances;

    @Autowired
    private MinorGameLogRepository minorGames;

    @Autowired
    private PlayerRepository players;

    @Autowired
    private HighlightTitleIngest highlightTitles;

    @Autowired
    private GameRecapIngest gameRecaps;

    @Autowired
    private JsonMapper appJson;

    private final JsonMapper json = JsonMapper.builder().build();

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
            return new DetailClient(GameDetailIngestTest.data(GameDetailIngestTest.scheduled7020(), Map.of()));
        }
    }

    /** 굳은 상세 12줄(7012 둘, 7011, 7009~7001)을 공 기록 줄이 없는 '예전에 받은 상세'로 되돌린다 */
    @BeforeEach
    void detailsWithoutTracks() {
        // 앱 시작 때 따라잡기는 10경기까지만 받는다. 남은 7002·7001도 받아 둔다(이미 받았으면 MLB를 부르지 않는다)
        clock.set(START);
        client.broken.clear();
        client.missing.clear();
        client.garbled.clear();
        client.beforeGarbled = null;
        client.interrupting = false;
        client.blocked = false;
        gameDetailIngest.fill(100);
        trackRows.deleteAll();
        asks.deleteAll(asks.findAll().stream()
                .filter(a -> a.getSubject() == MlbAsk.Subject.GAME_TRACK_FAILED).toList());
        clock.set(START);
        client.forget();
        client.broken.clear();
        client.missing.clear();
        client.garbled.clear();
        client.interrupting = false;
        client.blocked = false;
    }

    /** 테스트가 굳지 않은 채 남긴 상세는 지운다(앱 시작 때 실패한 7010은 그대로). 다음 준비가 다시 받아 굳힌다 */
    @AfterEach
    void dropUnfinishedDetails() {
        details.deleteAll(details.findAll().stream()
                .filter(d -> !d.isComplete() && d.getGamePk() != 7010L).toList());
    }

    @Test
    @DisplayName("굳은 상세는 있는데 공 기록이 없는 경기를 최근 경기부터 정한 수만큼 받고 상세는 건드리지 않는다")
    void fillsTracksForCompleteDetailsNewestFirstWithoutTouchingDetails() {
        // given
        List<String> detailsBefore = snapshot();

        // when
        String message = gameDetailIngest.fillTracks(3);

        // then
        // 경기마다 타석별 기록 1번만 묻는다(영상 목록은 묻지 않는다). 7012는 우리 선수가 둘이지만 한 번만 묻는다.
        // 7010은 상세가 굳지 않아(받다 실패) 대상이 아니다
        assertThat(client.playByPlayAsked).containsExactly(7012L, 7011L, 7009L);
        assertThat(client.contentAsked).isEmpty();
        assertThat(message).isEqualTo("지난 경기 공 기록 4개(경기 3개)");
        assertThat(tracks(LEE, 7012).values()).extracting(t -> t.pitches().size()).containsExactly(5, 3, 7, 4);
        // 이 응답에 타석이 없는 김하성은 빈 줄이다. 줄이 있으므로 다시 묻지 않는다
        assertThat(payload(KIM, 7012)).isEqualTo(PlayerGameTrack.NO_TRACKS);
        assertThat(trackRows.count()).isEqualTo(4);
        assertThat(snapshot()).isEqualTo(detailsBefore);
    }

    @Test
    @DisplayName("모두 채운 뒤에는 MLB를 더 묻지 않는다")
    void asksNothingOnceEveryGameHasTracks() {
        // given
        gameDetailIngest.fillTracks(100);
        assertThat(client.playByPlayAsked)
                .containsExactly(7012L, 7011L, 7009L, 7008L, 7007L, 7006L, 7005L, 7004L, 7003L, 7002L, 7001L);
        client.forget();

        // when
        String message = gameDetailIngest.fillTracks(100);

        // then
        assertThat(client.playByPlayAsked).isEmpty();
        assertThat(message).isEmpty();
    }

    @Test
    @DisplayName("MLB에 타석별 기록이 없는 경기는 빈 기록을 남겨 다시 묻지 않는다")
    void gameWithoutPlayByPlayKeepsAnEmptyRowAndIsNotAskedAgain() {
        // given
        client.missing.add(7012L);

        // when
        gameDetailIngest.fillTracks(1);
        gameDetailIngest.fillTracks(1);

        // then
        assertThat(client.playByPlayAsked).containsExactly(7012L, 7011L);
        assertThat(payload(KIM, 7012)).isEqualTo(PlayerGameTrack.NO_TRACKS);
        assertThat(payload(LEE, 7012)).isEqualTo(PlayerGameTrack.NO_TRACKS);
    }

    @Test
    @DisplayName("받다 실패한 경기는 6시간이 지날 때까지 건너뛰고 다음 경기를 받는다. 실패한 경기도 정한 수에 센다")
    void failedGameIsSkippedForSixHoursAndCountsTowardTheLimit() {
        // given
        client.broken.add(7012L);

        // when
        String first = gameDetailIngest.fillTracks(2);

        // then
        assertThat(client.playByPlayAsked).containsExactly(7012L, 7011L);
        assertThat(first).isEqualTo("지난 경기 공 기록 1개(경기 1개)");
        assertThat(trackRows.findByPlayerIdAndGamePk(LEE, 7012)).isEmpty();

        // given
        // 꼭 6시간 뒤: 아직 다시 묻지 않는다
        client.forget();
        client.broken.clear();
        clock.set(START.plus(Duration.ofHours(6)));

        // when
        gameDetailIngest.fillTracks(1);

        // then
        assertThat(client.playByPlayAsked).containsExactly(7009L);

        // given
        // 6시간에서 1초가 지나면 다시 묻는다
        client.forget();
        clock.set(START.plus(Duration.ofHours(6)).plusSeconds(1));

        // when
        gameDetailIngest.fillTracks(1);

        // then
        assertThat(client.playByPlayAsked).containsExactly(7012L);
        assertThat(tracks(LEE, 7012)).hasSize(4);
    }

    @Test
    @DisplayName("한 경기에서 예상 못 한 오류가 나도 그 경기만 건너뛰고 나머지를 받는다")
    void unexpectedErrorOnOneGameSkipsItAndKeepsGoing() {
        // given
        // 따라잡기는 한 단계가 던지면 뒤 단계가 돌지 않는다. 던지게 두면 이 경기가 실행마다 맨 앞에 다시 잡혀 수집 전체를 막는다
        client.garbled.add(7012L);

        // when
        String message = gameDetailIngest.fillTracks(2);

        // then
        assertThat(client.playByPlayAsked).containsExactly(7012L, 7011L);
        assertThat(message).isEqualTo("지난 경기 공 기록 1개(경기 1개)");
        assertThat(trackRows.findByPlayerIdAndGamePk(KIM, 7012)).isEmpty();
        assertThat(trackRows.findByPlayerIdAndGamePk(LEE, 7012)).isEmpty();

        // when
        // 다음 실행: 6시간이 지나기 전에는 그 경기를 다시 묻지 않는다
        client.forget();
        gameDetailIngest.fillTracks(1);

        // then
        assertThat(client.playByPlayAsked).containsExactly(7009L);
    }

    @Test
    @DisplayName("서버가 내려가며 끊기면(인터럽트) 경기를 실패로 적지 않고 그 실행을 끝낸다")
    void interruptedRunStopsWithoutMarkingGamesFailed() {
        // given
        client.interrupting = true;

        try {
            // when // then
            // 적어 두면 받지도 않은 경기를 한도(20경기)만큼 6시간 건너뛰고, 경기마다 error 로그가 남아 알람이 간다
            assertThatThrownBy(() -> gameDetailIngest.fillTracks(5)).isInstanceOf(IllegalStateException.class);
        } finally {
            // 인터럽트 표시가 아래 DB 조회와 다음 테스트로 넘어가지 않게 지운다
            Thread.interrupted();
        }
        assertThat(client.playByPlayAsked).containsExactly(7012L);
        assertThat(asks.findKeys(MlbAsk.Subject.GAME_TRACK_FAILED)).isEmpty();
    }

    @Test
    @DisplayName("새 경기 상세를 받다가 예상 못 한 오류가 나면 그 경기만 건너뛰고 '받아 봤음'을 남긴다")
    void unexpectedErrorWhileFetchingADetailSkipsOnlyThatGame() {
        // given
        // 7009·7008을 아직 받지 않은 경기로 되돌린다. 7009는 받는 중에 MLB 오류가 아닌 예외가 난다
        details.deleteAll(List.of(details.findByPlayerIdAndGamePk(KIM, 7009).orElseThrow(),
                details.findByPlayerIdAndGamePk(KIM, 7008).orElseThrow()));
        client.garbled.add(7009L);

        // when
        String message = gameDetailIngest.fill(10);

        // then
        // 던지면 따라잡기의 뒤 단계가 돌지 않고, 7009가 실행마다 맨 앞에 다시 잡혀 계속 막는다
        assertThat(client.playByPlayAsked).containsExactly(7009L, 7008L);
        assertThat(message).isEqualTo("경기 상세 1개(경기 1개)");
        assertThat(details.findByPlayerIdAndGamePk(KIM, 7008).orElseThrow().isComplete()).isTrue();
        // 7009에는 '받아 봤음'(굳지 않은 없음)을 지금 시각으로 남긴다. 다시 묻는 것은 이 시각에서 6시간 뒤다
        // (그 간격은 GameDetailIngestTest가 MLB 오류로 실패한 경기로 본다. 남기는 방법이 같다)
        PlayerGameDetail tried = details.findByPlayerIdAndGamePk(KIM, 7009).orElseThrow();
        assertThat(tried.isComplete()).isFalse();
        assertThat(tried.getFetchedAt()).isEqualTo(START);

        // given
        client.forget();

        // when
        gameDetailIngest.fill(10);

        // then
        // 다음 실행에서 7009가 다시 맨 앞에 잡히지 않는다
        assertThat(client.playByPlayAsked).isEmpty();
    }

    @Test
    @DisplayName("새 경기 상세를 받다가 서버가 내려가며 끊기면(인터럽트) 그 경기를 받아 봤다고 적지 않고 실행을 끝낸다")
    void interruptedDetailFetchStopsWithoutMarkingTheGameTried() {
        // given
        details.deleteAll(List.of(details.findByPlayerIdAndGamePk(KIM, 7009).orElseThrow(),
                details.findByPlayerIdAndGamePk(KIM, 7008).orElseThrow()));
        client.interrupting = true;

        try {
            // when // then
            assertThatThrownBy(() -> gameDetailIngest.fill(10)).isInstanceOf(IllegalStateException.class);
        } finally {
            // 인터럽트 표시가 아래 DB 조회와 다음 테스트로 넘어가지 않게 지운다
            Thread.interrupted();
        }
        assertThat(client.playByPlayAsked).containsExactly(7009L);
        assertThat(details.findByPlayerIdAndGamePk(KIM, 7009)).isEmpty();
        assertThat(details.findByPlayerIdAndGamePk(KIM, 7008)).isEmpty();
    }

    @Test
    @DisplayName("예상 못 한 오류로 건너뛰는 경기에서도 이미 굳은 선수의 상세는 굳은 채로 둔다")
    void unexpectedErrorKeepsDetailsThatAreAlreadyComplete() {
        // given
        // 7012(김하성·이정후)를 아직 받지 않은 경기로 되돌린다. 받는 사이 김하성의 상세만 굳는다
        // (상세는 선수마다 따로 저장해 앞 선수만 저장된 뒤 오류가 나거나, 다른 실행이 그사이 굳힌 경우)
        PlayerGameDetail kim = details.findByPlayerIdAndGamePk(KIM, 7012).orElseThrow();
        String payload = kim.getPayload();
        Instant fetchedEarlier = START.minusSeconds(60);
        details.deleteAll(List.of(kim, details.findByPlayerIdAndGamePk(LEE, 7012).orElseThrow()));
        client.garbled.add(7012L);
        client.beforeGarbled = () -> {
            PlayerGameDetail done = new PlayerGameDetail(KIM, 7012);
            done.update(payload, true, fetchedEarlier);
            details.save(done);
        };

        // when
        gameDetailIngest.fill(10);

        // then
        assertThat(client.playByPlayAsked).containsExactly(7012L);
        // 김하성의 상세는 그대로다. '받아 봤음'을 남기면 굳지 않은 것으로 되돌아가 6시간마다 다시 받는다
        PlayerGameDetail kept = details.findByPlayerIdAndGamePk(KIM, 7012).orElseThrow();
        assertThat(kept.isComplete()).isTrue();
        assertThat(kept.getPayload()).isEqualTo(payload);
        assertThat(kept.getFetchedAt()).isEqualTo(fetchedEarlier);
        // 상세가 아직 없는 이정후에게만 '받아 봤음'을 남긴다
        assertThat(details.findByPlayerIdAndGamePk(LEE, 7012).orElseThrow().isComplete()).isFalse();
    }

    @Test
    @DisplayName("'받아 봤음'을 넣으려는 순간 다른 서버가 같은 상세를 먼저 넣었으면 그쪽 것을 두고 다음 경기로 넘어간다")
    void detailSavedByAnotherServerWhileMarkingIsKept() {
        // given
        // 7009·7008을 아직 받지 않은 경기로 되돌린다. 7009는 받는 중에 예상 못 한 오류가 난다
        String payload = details.findByPlayerIdAndGamePk(KIM, 7009).orElseThrow().getPayload();
        details.deleteAll(List.of(details.findByPlayerIdAndGamePk(KIM, 7009).orElseThrow(),
                details.findByPlayerIdAndGamePk(KIM, 7008).orElseThrow()));
        client.garbled.add(7009L);
        // 배포로 서버가 바뀌는 순간 옛 서버와 겹치는 경우다. 찾기와 넣기 사이에 끼어드는 것은 실제 DB만으로 만들 수 없어,
        // 첫 저장 직전에 다른 서버의 저장을 끼워 넣는다(그 밖의 조회와 저장은 실제 저장소 그대로이고 키 중복도 DB가 낸다)
        PlayerGameDetailRepository racing = mock(PlayerGameDetailRepository.class, delegatesTo(details));
        doAnswer(saving -> {
            PlayerGameDetail other = new PlayerGameDetail(KIM, 7009);
            other.update(payload, true, START);
            details.save(other);
            return details.save(saving.<PlayerGameDetail>getArgument(0));
        }).doAnswer(delegatesTo(details)).when(racing).save(any());
        GameDetailIngest overlapping = new GameDetailIngest(client, appearances, minorGames, racing, trackRows, players,
                asks, highlightTitles, gameRecaps, appJson, clock);

        // when
        String message = overlapping.fill(10);

        // then
        // 키 중복을 던지면 따라잡기가 실패로 끝나고 뒤 단계가 돌지 않는다
        assertThat(client.playByPlayAsked).containsExactly(7009L, 7008L);
        assertThat(message).isEqualTo("경기 상세 1개(경기 1개)");
        PlayerGameDetail kept = details.findByPlayerIdAndGamePk(KIM, 7009).orElseThrow();
        assertThat(kept.isComplete()).isTrue();
        assertThat(kept.getPayload()).isEqualTo(payload);
    }

    @Test
    @DisplayName("MLB가 거절하면(403·429) 그대로 던져 그 실행을 멈춘다")
    void blockedByMlbStopsTheRun() {
        // given
        client.blocked = true;

        // when // then
        assertThatThrownBy(() -> gameDetailIngest.fillTracks(5)).isInstanceOf(MlbBlockedException.class);
        assertThat(client.playByPlayAsked).containsExactly(7012L);
        assertThat(trackRows.count()).isZero();
    }

    @Test
    @DisplayName("따라잡기가 돌 때마다 지난 경기의 공 기록을 채운다")
    void catchUpFillsTracks() {
        // when
        IngestLog log = ingestService.catchUp(false);

        // then
        // 상세는 이미 모두 굳어 있어 다시 받지 않고, 공 기록만 12줄(11경기)을 채운다
        assertThat(log.getMessage()).contains("지난 경기 공 기록 12개(경기 11개)");
        assertThat(client.contentAsked).isEmpty();
        assertThat(IngestService.TRACK_GAMES_PER_RUN).isEqualTo(20);
        assertThat(details.findCompleteWithoutTrack()).isEmpty();
    }

    private List<String> snapshot() {
        return details.findAll().stream()
                .map(d -> d.getPlayerId() + " " + d.getGamePk() + " " + d.isComplete() + " " + d.getFetchedAt() + " "
                        + d.getPayload())
                .toList();
    }

    private String payload(long playerId, long gamePk) {
        return trackRows.findByPlayerIdAndGamePk(playerId, gamePk).map(PlayerGameTrack::getPayload).orElseThrow();
    }

    private Map<String, PlayTrack> tracks(long playerId, long gamePk) {
        return json.readValue(payload(playerId, gamePk), new TypeReference<>() {
        });
    }
}
