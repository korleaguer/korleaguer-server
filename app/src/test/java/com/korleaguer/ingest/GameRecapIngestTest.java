package com.korleaguer.ingest;

import com.korleaguer.client.MlbApiException;
import com.korleaguer.client.MlbBlockedException;
import com.korleaguer.client.MlbGameContent;
import com.korleaguer.client.SampleMlbClient;
import com.korleaguer.domain.GameRecap;
import com.korleaguer.domain.GameRecapRepository;
import com.korleaguer.domain.MlbAsk;
import com.korleaguer.domain.MlbAskRepository;
import com.korleaguer.domain.PlayerGameDetailRepository;
import com.korleaguer.ingest.GameDetailIngestTest.DetailClient;
import com.korleaguer.support.MutableClock;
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

import java.time.Duration;
import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 경기 전체 하이라이트(이슈 #629): 새 경기는 상세를 받을 때 함께 저장하고, 전에 받아 굳은 지난 경기는 조금씩 채운다.
 * 선수·경기는 GameDetailIngestTest와 같다(김하성은 7001~7012, 이정후는 7012만). 영상 목록은 저장해 둔 실제 응답이라 우리 선수 영상은
 * 이정후 것만 있다. 그래서 채우기 대상은 이정후가 뛴 7012뿐이고, 다른 경기는 상세를 이정후 것으로 더해 만든다.
 * 수집이 표 전체를 보고 시계를 시즌 중으로 옮겨서 전용 H2를 쓴다.
 */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:game-recap-ingest-test;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
        "roster.baseball[0].name-ko=김하성",
        "roster.baseball[0].mlb-id=673490",
        "roster.baseball[1].name-ko=이정후",
        "roster.baseball[1].mlb-id=808982"
})
@ActiveProfiles("test")
@DirtiesContext
class GameRecapIngestTest {

    private static final long LEE = 2;
    private static final Instant START = Instant.parse("2026-08-10T18:00:00Z");
    /** 저장해 둔 응답의 경기 하이라이트(3분 11초) */
    private static final int RECAP_SEC = 191;

    @Autowired
    private GameRecapIngest gameRecapIngest;

    @Autowired
    private GameDetailIngest gameDetailIngest;

    @Autowired
    private RecapClient client;

    @Autowired
    private MutableClock clock;

    @Autowired
    private GameRecapRepository recaps;

    @Autowired
    private PlayerGameDetailRepository details;

    @Autowired
    private MlbAskRepository asks;

    @TestConfiguration
    static class Scenario {

        @Bean
        @Primary
        MutableClock mutableClock() {
            return new MutableClock(START);
        }

        @Bean
        @Primary
        RecapClient recapClient() {
            return new RecapClient(GameDetailIngestTest.data(GameDetailIngestTest.scheduled7020(), Map.of()));
        }
    }

    /** 경기마다 영상 목록 응답을 바꿀 수 있는 가짜 MLB */
    static class RecapClient extends DetailClient {

        /** 경기 하이라이트가 없는 경기 */
        final Set<Long> withoutRecap = new HashSet<>();
        /** 영상 목록을 받다 MLB 오류가 나는 경기 */
        final Set<Long> brokenContent = new HashSet<>();
        volatile boolean blockedContent;

        RecapClient(SampleMlbClient.Data data) {
            super(data);
        }

        @Override
        public MlbGameContent getGameContent(long gamePk) {
            MlbGameContent content = super.getGameContent(gamePk);
            if (blockedContent) {
                throw new MlbBlockedException("MLB refused: test", null);
            }
            if (brokenContent.contains(gamePk)) {
                throw new MlbApiException("MLB request failed: test", null);
            }
            return withoutRecap.contains(gamePk) ? new MlbGameContent(content.highlights(), null) : content;
        }
    }

    /** 이정후 영상이 있는 굳은 상세가 세 경기(7012, 7011, 7009)이고 경기 하이라이트는 아직 하나도 없다 */
    @BeforeEach
    void completeDetailsWithoutRecaps() {
        clock.set(START);
        client.withoutRecap.clear();
        client.brokenContent.clear();
        client.blockedContent = false;
        client.broken.clear();
        gameDetailIngest.fill(100);
        String withVideos = details.findByPlayerIdAndGamePk(LEE, 7012).orElseThrow().getPayload();
        for (long gamePk : List.of(7011L, 7009L)) {
            details.findByPlayerIdAndGamePk(1, gamePk).ifPresent(row -> {
                row.update(withVideos, true, START);
                details.save(row);
            });
        }
        recaps.deleteAll();
        asks.deleteAll(asks.findAll().stream().filter(a -> a.getSubject() == MlbAsk.Subject.GAME_RECAP_FAILED).toList());
        client.forget();
    }

    @Test
    @DisplayName("우리 선수 영상이 있는 지난 경기만 최근 경기부터 정한 수만큼 영상 목록을 받아 하이라이트를 저장한다")
    void fillsOnlyGamesWithOurVideosNewestFirst() {
        // when
        String message = gameRecapIngest.fill(2);

        // then
        assertThat(client.contentAsked).containsExactly(7012L, 7011L);
        assertThat(client.playByPlayAsked).isEmpty();
        assertThat(message).isEqualTo("경기 하이라이트 2경기");
        GameRecap saved = recaps.findById(7012L).orElseThrow();
        assertThat(saved.toHighlight().durationSec()).isEqualTo(RECAP_SEC);
        assertThat(saved.toHighlight().hlsUrl()).endsWith(".m3u8");
        assertThat(saved.toHighlight().mp4Url()).contains("1280x720");
        assertThat(saved.toHighlight().imageUrl()).contains("w_960");

        // when
        gameRecapIngest.fill(100);
        gameRecapIngest.fill(100);

        // then
        // 영상이 없는 나머지 경기는 묻지 않고, 다 채운 뒤에는 더 묻지 않는다
        assertThat(client.contentAsked).containsExactly(7012L, 7011L, 7009L);
    }

    @Test
    @DisplayName("하이라이트가 없는 경기는 없다고 남겨 다시 묻지 않는다")
    void gameWithoutRecapIsNotAskedAgain() {
        // given
        client.withoutRecap.add(7012L);

        // when
        gameRecapIngest.fill(1);
        gameRecapIngest.fill(1);

        // then
        assertThat(client.contentAsked).containsExactly(7012L, 7011L);
        assertThat(recaps.findById(7012L).orElseThrow().hasVideo()).isFalse();
        assertThat(recaps.findById(7011L).orElseThrow().hasVideo()).isTrue();
    }

    @Test
    @DisplayName("받다 실패한 경기는 6시간이 지날 때까지 건너뛰고 다음 경기를 받는다")
    void failedGameIsSkippedForSixHours() {
        // given
        client.brokenContent.add(7012L);

        // when
        gameRecapIngest.fill(2);

        // then
        assertThat(client.contentAsked).containsExactly(7012L, 7011L);
        assertThat(recaps.findById(7012L)).isEmpty();

        // given
        client.brokenContent.clear();
        client.forget();
        clock.set(START.plus(Duration.ofHours(6)));

        // when
        gameRecapIngest.fill(1);

        // then
        assertThat(client.contentAsked).containsExactly(7009L);

        // given
        client.forget();
        clock.set(START.plus(Duration.ofHours(6)).plusSeconds(1));

        // when
        gameRecapIngest.fill(1);

        // then
        assertThat(client.contentAsked).containsExactly(7012L);
        assertThat(recaps.findById(7012L).orElseThrow().hasVideo()).isTrue();
    }

    @Test
    @DisplayName("MLB가 막으면 그 경기를 실패로 적지 않고 실행을 멈춘다")
    void blockedRunStops() {
        // given
        client.blockedContent = true;

        // when // then
        assertThatThrownBy(() -> gameRecapIngest.fill(5)).isInstanceOf(MlbBlockedException.class);
        assertThat(client.contentAsked).containsExactly(7012L);
        assertThat(asks.findKeys(MlbAsk.Subject.GAME_RECAP_FAILED)).isEmpty();
    }

    @Test
    @DisplayName("새 경기는 상세를 받을 때 온 영상 목록으로 하이라이트까지 저장해 MLB를 더 묻지 않는다")
    void newGameKeepsItsRecapWithTheDetail() {
        // given
        details.delete(details.findByPlayerIdAndGamePk(LEE, 7012).orElseThrow());

        // when
        gameDetailIngest.fill(1);

        // then
        assertThat(client.contentAsked).containsExactly(7012L);
        assertThat(recaps.findById(7012L).orElseThrow().toHighlight().durationSec()).isEqualTo(RECAP_SEC);
    }

    @Test
    @DisplayName("하이라이트가 아직 안 올라왔으면 경기가 굳을 때만 '없음'을 남긴다")
    void missingRecapIsKeptOnlyWhenTheGameIsComplete() {
        // given
        MlbGameContent content = new MlbGameContent(null, null);

        // when
        gameRecapIngest.keep(7001L, content, false, START);

        // then
        assertThat(recaps.findById(7001L)).isEmpty();

        // when
        gameRecapIngest.keep(7001L, content, true, START);

        // then
        assertThat(recaps.findById(7001L).orElseThrow().hasVideo()).isFalse();
    }

    @Test
    @DisplayName("먼저 받아 둔 하이라이트는 굳을 때 받은 영상 목록에 없어도 지우지 않는다")
    void savedRecapIsNotReplacedByNone() {
        // given
        gameRecapIngest.keep(7001L, client.getGameContent(7001L), false, START);

        // when
        gameRecapIngest.keep(7001L, new MlbGameContent(null, null), true, START);

        // then
        assertThat(recaps.findById(7001L).orElseThrow().toHighlight().durationSec()).isEqualTo(RECAP_SEC);
    }
}
