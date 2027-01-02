package com.korleaguer.api;

import com.korleaguer.api.game.GameDetailService;
import com.korleaguer.client.MlbApiException;
import com.korleaguer.client.MlbClient;
import com.korleaguer.client.MlbGameContent;
import com.korleaguer.client.MlbPlayByPlay;
import com.korleaguer.client.SampleMlbClient;
import com.korleaguer.config.ResponseCaches;
import com.korleaguer.domain.HighlightTitle;
import com.korleaguer.domain.HighlightTitleRepository;
import com.korleaguer.domain.PlayerGameDetail;
import com.korleaguer.domain.PlayerGameDetailRepository;
import com.korleaguer.domain.GameRecap;
import com.korleaguer.domain.GameRecapRepository;
import com.korleaguer.domain.PlayerGameTrack;
import com.korleaguer.domain.PlayerGameTrackRepository;
import com.korleaguer.ingest.GameDetailIngest;
import com.korleaguer.video.PlayVideoFinder;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.core.io.ClassPathResource;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.io.InputStream;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 경기 상세 API. 샘플 데이터(경기 1001…)에 가짜 MLB 타석 기록(이정후 2026-09-18 실제 응답)을 붙여 본다.
 * 상세는 수집이 미리 받아 두고(GameDetailIngest), API는 DB만 읽는다(이슈 #229). API 요청으로는 MLB를 한 번도 부르지 않는다.
 * 시계는 2026-11-01(샘플 경기는 9월에 끝남 → 하루 넘게 지나 받으므로 굳힌다).
 * 경기 1003에는 공 궤적 좌표까지 있는 응답(이정후 2026-04-30, playbyplay-823471.json)을 붙인다(이슈 #598).
 */
@SpringBootTest(properties =
        "spring.datasource.url=jdbc:h2:mem:game-detail-test;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1")
@AutoConfigureMockMvc
@ActiveProfiles("test")
class GameDetailApiTest {

    /** 실패하는 경기(MLB 오류). 수집이 받지 못해 상세가 없다 */
    static final long BROKEN_GAME = 1002;
    /** 공 궤적 좌표가 있는 타석별 기록을 주는 경기 */
    static final long TRACKED_GAME = 1003;

    @Autowired
    private GameRecapRepository recaps;

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private Fakes fakes;

    @Autowired
    private GameDetailIngest gameDetailIngest;

    @Autowired
    private PlayerGameDetailRepository details;

    @Autowired
    private PlayerGameTrackRepository trackRows;

    @Autowired
    private HighlightTitleRepository highlightTitles;

    @Autowired
    private ResponseCaches responseCaches;

    private final JsonMapper json = JsonMapper.builder().build();

    /** 수집이 남은 상세를 모두 받아 둔다(앱 시작 때 따라잡기는 한 번에 10경기까지만 받는다) */
    @BeforeEach
    void ingestDetails() {
        gameDetailIngest.fill(1000);
    }

    @Test
    @DisplayName("저장된 경기 상세는 여러 번 열어도 MLB에 묻지 않고 보여 준다")
    void savedDetailIsReadWithoutCallingMlb() throws Exception {
        // given
        int before = fakes.mlbCalls();

        // when // then
        for (int i = 0; i < 2; i++) {
            mockMvc.perform(get("/api/players/1/games/1001"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.playerId").value(1))
                    .andExpect(jsonPath("$.gamePk").value(1001))
                    .andExpect(jsonPath("$.available").value(true))
                    .andExpect(jsonPath("$.clips").value(true))
                    .andExpect(jsonPath("$.role").value("HITTER"))
                    .andExpect(jsonPath("$.plays", hasSize(4)))
                    .andExpect(jsonPath("$.plays[0].resultKo").value("홈런"))
                    .andExpect(jsonPath("$.plays[0].exitKmh").value(157))
                    .andExpect(jsonPath("$.highlights", hasSize(1)))
                    .andExpect(jsonPath("$.highlights[0].durationSec").value(30));
        }
        assertThat(fakes.mlbCalls()).isEqualTo(before);
        assertThat(details.findByPlayerIdAndGamePk(1, 1001)).hasValueSatisfying(d -> assertThat(d.isComplete()).isTrue());
    }

    @Test
    @DisplayName("나중에 저장된 한국어 제목이 이미 받아 둔 하이라이트에 붙는다")
    void highlightKoreanTitleComesFromTheTitleTableAndShowsOnTheAlreadySavedDetail() throws Exception {
        // given
        String title = "Jung Hoo Lee's solo home run (10)";

        // when // then
        mockMvc.perform(get("/api/players/1/games/1001"))
                .andExpect(jsonPath("$.highlights[0].title").value(title))
                .andExpect(jsonPath("$.highlights[0].titleKo").doesNotExist());

        // given
        int before = fakes.mlbCalls();

        // 번역이 나중에 생겨도 이미 굳은 상세(DB)에 바로 붙는다. MLB는 부르지 않는다
        HighlightTitle row = new HighlightTitle(title);
        row.translated("솔로 홈런 (시즌 10호)", "test/t1", Instant.parse("2026-11-01T11:00:00Z"));
        highlightTitles.save(row);
        try {
            // when // then
            mockMvc.perform(get("/api/players/1/games/1001"))
                    .andExpect(jsonPath("$.highlights[0].titleKo").value("솔로 홈런 (시즌 10호)"));
            assertThat(fakes.mlbCalls()).isEqualTo(before);
            // 저장된 상세 JSON에는 한국어 제목을 넣지 않는다
            assertThat(details.findByPlayerIdAndGamePk(1, 1001).orElseThrow().getPayload())
                    .doesNotContain("솔로 홈런");
        } finally {
            highlightTitles.delete(row);
        }
    }

    @Test
    @DisplayName("하이라이트 제목이 모두 비어 있어도 경기 상세가 열리고 한국어 제목은 없다")
    void detailOpensWhenEveryHighlightTitleIsMissing() throws Exception {
        // given
        PlayerGameDetail saved = details.findByPlayerIdAndGamePk(1, 1001).orElseThrow();
        String original = saved.getPayload();
        String untitled = original.replace("\"title\":\"Jung Hoo Lee's solo home run (10)\"", "\"title\":null");
        assertThat(untitled).isNotEqualTo(original);
        saved.update(untitled, true, Instant.parse("2026-11-01T11:00:00Z"));
        details.save(saved);
        try {
            // when // then
            mockMvc.perform(get("/api/players/1/games/1001"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.highlights", hasSize(1)))
                    .andExpect(jsonPath("$.highlights[0].title").doesNotExist())
                    .andExpect(jsonPath("$.highlights[0].titleKo").doesNotExist());
        } finally {
            saved.update(original, true, Instant.parse("2026-11-01T11:00:00Z"));
            details.save(saved);
        }
    }

    @Test
    @DisplayName("저장된 경기 상세가 null이면 오류 없이 상세 없음으로 답한다")
    void detailStoredAsJsonNullIsUnavailable() throws Exception {
        // given
        PlayerGameDetail saved = details.findByPlayerIdAndGamePk(1, 1001).orElseThrow();
        String original = saved.getPayload();
        saved.update("null", true, Instant.parse("2026-11-01T11:00:00Z"));
        details.save(saved);
        try {
            // when // then
            mockMvc.perform(get("/api/players/1/games/1001"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.available").value(false));
        } finally {
            saved.update(original, true, Instant.parse("2026-11-01T11:00:00Z"));
            details.save(saved);
        }
    }

    @Test
    @DisplayName("공 영상을 밖에 묻는 조회가 꽉 차면 기다리지 않고 503으로 돌려보내고, 비면 다시 받는다")
    void clipLookupBeyondTheSlotsIs503() throws Exception {
        // given
        String body = mockMvc.perform(get("/api/players/1/games/1001")).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        JsonNode plays = json.readTree(body).get("plays");
        List<String> ids = new ArrayList<>();
        // 첫 공은 다른 테스트(clipIsAskedOnlyForPlaysOfThatDetailAndKept)가 쓰므로 건너뛴다(받은 영상 주소는 DB에 남는다)
        String first = plays.get(0).path("playId").asString();
        for (JsonNode play : plays) {
            String id = play.path("playId").asString();
            if (!id.isEmpty() && !id.equals(first) && !ids.contains(id)) {
                ids.add(id);
            }
        }
        assertThat(ids).hasSizeGreaterThan(GameDetailService.CLIP_LOOKUP_SLOTS);
        fakes.entered = new CountDownLatch(GameDetailService.CLIP_LOOKUP_SLOTS);
        fakes.hold = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(GameDetailService.CLIP_LOOKUP_SLOTS);
        try {
            List<Future<Integer>> busy = new ArrayList<>();
            for (int i = 0; i < GameDetailService.CLIP_LOOKUP_SLOTS; i++) {
                String id = ids.get(i);
                busy.add(pool.submit(() -> mockMvc.perform(get("/api/players/1/games/1001/clips/" + id))
                        .andReturn().getResponse().getStatus()));
            }
            assertThat(fakes.entered.await(10, TimeUnit.SECONDS)).isTrue();
            String extra = ids.get(GameDetailService.CLIP_LOOKUP_SLOTS);

            // when // then
            mockMvc.perform(get("/api/players/1/games/1001/clips/" + extra))
                    .andExpect(status().isServiceUnavailable());

            fakes.hold.countDown();
            for (Future<Integer> f : busy) {
                assertThat(f.get(10, TimeUnit.SECONDS)).isEqualTo(200);
            }
            fakes.hold = null;
            mockMvc.perform(get("/api/players/1/games/1001/clips/" + extra))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.mp4Url").value(Fakes.CLIP));
        } finally {
            fakes.hold = null;
            pool.shutdownNow();
        }
    }

    @Test
    @DisplayName("공 영상은 그 경기 상세에 있는 공만 Savant에 묻고 두 번 묻지 않는다")
    void clipIsAskedOnlyForPlaysOfThatDetailAndKept() throws Exception {
        // given
        String body = mockMvc.perform(get("/api/players/1/games/1001")).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        String playId = json.readTree(body).at("/plays/0/playId").asString();
        fakes.savantAsked.clear();

        // when // then
        mockMvc.perform(get("/api/players/1/games/1001/clips/" + playId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.mp4Url").value(Fakes.CLIP));
        mockMvc.perform(get("/api/players/1/games/1001/clips/" + playId)).andExpect(status().isOk());
        assertThat(fakes.savantAsked).containsExactly(playId);

        // when // then
        // 그 경기 상세에 없는 공 번호, 공 번호가 아닌 것은 Savant에 묻지 않는다
        mockMvc.perform(get("/api/players/1/games/1001/clips/00000000-0000-0000-0000-000000000000"))
                .andExpect(status().isNotFound());
        mockMvc.perform(get("/api/players/1/games/1001/clips/not-a-play")).andExpect(status().isNotFound());
        assertThat(fakes.savantAsked).containsExactly(playId);
    }

    @Test
    @DisplayName("영상 메뉴는 받아 둔 하이라이트를 최신 경기부터 경기 한 줄과 함께 보여 주고 MLB에 묻지 않는다")
    void videosListSavedHighlightsNewestFirstWithTheGameLine() throws Exception {
        // given
        responseCaches.clearQuietly(ResponseCaches.VIDEOS);
        int before = fakes.mlbCalls();

        // when
        String body = mockMvc.perform(get("/api/videos"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.season").value(2026))
                .andExpect(jsonPath("$.videos[0].game.playerId").value(1))
                .andExpect(jsonPath("$.videos[0].game.summary").isNotEmpty())
                .andExpect(jsonPath("$.videos[0].highlight.title").value("Jung Hoo Lee's solo home run (10)"))
                .andExpect(jsonPath("$.videos[0].highlight.durationSec").value(30))
                .andReturn().getResponse().getContentAsString();

        // then
        JsonNode videos = json.readTree(body).path("videos");
        List<String> starts = new ArrayList<>();
        List<Long> gameIds = new ArrayList<>();
        for (JsonNode video : videos) {
            starts.add(video.at("/game/startTimeKst").asString());
            gameIds.add(video.at("/game/gameId").asLong());
        }
        // 가짜 MLB는 모든 경기에 이정후 하이라이트 하나를 준다. 받아 둔 메이저 경기마다 한 개씩, 받지 못한 경기는 없다
        long savedWithHighlights = details.findAll().stream()
                .filter(d -> d.getPlayerId() == 1 && d.getPayload() != null
                        && d.getPayload().contains("\"mp4Url\"") && gameIds.contains(d.getGamePk()))
                .count();
        assertThat(videos.size()).isGreaterThan(1).isEqualTo((int) savedWithHighlights);
        assertThat(gameIds).doesNotContain(BROKEN_GAME);
        assertThat(starts).isSortedAccordingTo(Collections.reverseOrder());
        assertThat(fakes.mlbCalls()).isEqualTo(before);
    }

    @Test
    @DisplayName("영상 메뉴는 영상이 있는 경기마다 경기 전체 하이라이트를 하나씩 주고, 하이라이트가 없는 경기는 뺀다")
    void videosCarryOneRecapPerGameWithVideos() throws Exception {
        // given
        responseCaches.clearQuietly(ResponseCaches.VIDEOS);
        GameRecap saved = recaps.findById(1001L).orElseThrow();
        GameRecap none = new GameRecap(1001);
        none.update(null, Instant.parse("2026-11-01T11:00:00Z"));
        recaps.save(none);
        try {
            // when
            String body = mockMvc.perform(get("/api/videos"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.recaps[0].highlight.durationSec").value(191))
                    .andExpect(jsonPath("$.recaps[0].highlight.title").doesNotExist())
                    .andReturn().getResponse().getContentAsString();

            // then
            Set<Long> games = new HashSet<>();
            for (JsonNode video : json.readTree(body).path("videos")) {
                games.add(video.at("/game/gameId").asLong());
            }
            List<Long> recapGames = new ArrayList<>();
            for (JsonNode recap : json.readTree(body).path("recaps")) {
                recapGames.add(recap.path("gameId").asLong());
            }
            assertThat(games).contains(1001L);
            games.remove(1001L);
            assertThat(recapGames).containsExactlyInAnyOrderElementsOf(games);
        } finally {
            recaps.save(saved);
            responseCaches.clearQuietly(ResponseCaches.VIDEOS);
        }
    }

    @Test
    @DisplayName("한국어 제목이 나중에 저장되면 수집 뒤 캐시를 비울 때 영상 메뉴에도 붙는다")
    void videosPickUpAKoreanTitleSavedLaterOnceCachesAreCleared() throws Exception {
        // given
        responseCaches.clearQuietly(ResponseCaches.VIDEOS);
        mockMvc.perform(get("/api/videos"))
                .andExpect(jsonPath("$.videos[0].highlight.titleKo").doesNotExist());
        HighlightTitle row = new HighlightTitle("Jung Hoo Lee's solo home run (10)");
        row.translated("솔로 홈런 (시즌 10호)", "test/t1", Instant.parse("2026-11-01T11:00:00Z"));
        highlightTitles.save(row);
        try {
            // when
            // 수집이 끝나면 부르는 것과 같다. 제목 표만 바뀌었으므로 영상 목록 캐시만 비운다
            boolean cleared = responseCaches.clearIfDataChanged("테스트: 하이라이트 제목 번역");

            // then
            assertThat(cleared).isTrue();
            mockMvc.perform(get("/api/videos"))
                    .andExpect(jsonPath("$.videos[0].highlight.titleKo").value("솔로 홈런 (시즌 10호)"));
        } finally {
            highlightTitles.delete(row);
            responseCaches.clearQuietly(ResponseCaches.VIDEOS);
        }
    }

    @Test
    @DisplayName("타석마다 그 타석에 들어온 공 기록이 붙고 궤적 좌표와 타구가 간 곳까지 내려간다")
    void everyPlayCarriesItsPitchesWithFlightAndHitSpot() throws Exception {
        // when // then
        // 2회 우전 안타: 공 넷, 마지막 슬라이더가 인플레이. 1사 1루 0:2에서 시작했다
        mockMvc.perform(get("/api/players/1/games/" + TRACKED_GAME))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.plays", hasSize(5)))
                .andExpect(jsonPath("$.plays[0].track.batSide").value("L"))
                .andExpect(jsonPath("$.plays[0].track.pitchHand").value("L"))
                .andExpect(jsonPath("$.plays[0].track.onFirst").value(true))
                .andExpect(jsonPath("$.plays[0].track.onThird").value(false))
                .andExpect(jsonPath("$.plays[0].track.outsBefore").value(1))
                .andExpect(jsonPath("$.plays[0].track.homeScoreBefore").value(2))
                .andExpect(jsonPath("$.plays[0].track.runnersAfter.first").value(true))
                .andExpect(jsonPath("$.plays[0].track.runnersAfter.second").value(false))
                .andExpect(jsonPath("$.plays[0].track.runnersAfter.third").value(true))
                .andExpect(jsonPath("$.plays[0].track.hitSpot.x").value(144.7))
                .andExpect(jsonPath("$.plays[0].track.hitSpot.y").value(217.0))
                .andExpect(jsonPath("$.plays[0].track.pitches", hasSize(4)))
                .andExpect(jsonPath("$.plays[0].track.pitches[3].call").value("IN_PLAY"))
                .andExpect(jsonPath("$.plays[0].track.pitches[3].callKo").value("타격"))
                .andExpect(jsonPath("$.plays[0].track.pitches[3].pitchKo").value("슬라이더"))
                .andExpect(jsonPath("$.plays[0].track.pitches[3].pitchKmh").value(140))
                .andExpect(jsonPath("$.plays[0].track.pitches[3].balls").value(1))
                .andExpect(jsonPath("$.plays[0].track.pitches[3].strikes").value(2))
                .andExpect(jsonPath("$.plays[0].track.pitches[3].flight.x0").value(1.473))
                .andExpect(jsonPath("$.plays[0].track.pitches[3].flight.vy0").value(-127.052))
                .andExpect(jsonPath("$.plays[0].track.pitches[3].flight.az").value(-33.497))
                .andExpect(jsonPath("$.plays[0].track.pitches[3].flight.plateTime").value(0.433))
                .andExpect(jsonPath("$.plays[0].track.pitches[3].flight.extension").value(6.981))
                .andExpect(jsonPath("$.plays[0].track.pitches[3].flight.zoneTop").value(3.224))
                .andExpect(jsonPath("$.plays[0].track.pitches[3].flight.zoneBottom").value(1.627))
                // 6회 볼넷: 친 공이 없어 타구 자리가 없다. 9회 적시타는 공 하나
                .andExpect(jsonPath("$.plays[2].track.hitSpot").value(nullValue()))
                .andExpect(jsonPath("$.plays[2].track.pitches", hasSize(5)))
                .andExpect(jsonPath("$.plays[4].track.pitches", hasSize(1)))
                .andExpect(jsonPath("$.plays[4].track.awayScoreAfter").value(5));
    }

    @Test
    @DisplayName("타석 뒤 주자가 생기기 전에 저장한 공 기록은 그 값만 비우고 나머지는 그대로 준다")
    void tracksSavedBeforeRunnersAfterStillRead() throws Exception {
        // given
        // 이슈 #606 전에 저장한 줄처럼 타석마다 runnersAfter 필드가 없다
        PlayerGameTrack saved = trackRows.findByPlayerIdAndGamePk(1, TRACKED_GAME).orElseThrow();
        String original = saved.getPayload();
        ObjectNode old = (ObjectNode) json.readTree(original);
        old.forEach(track -> ((ObjectNode) track).remove("runnersAfter"));
        saved.update(json.writeValueAsString(old), Instant.parse("2026-11-01T11:00:00Z"));
        trackRows.save(saved);
        try {
            // when // then
            mockMvc.perform(get("/api/players/1/games/" + TRACKED_GAME))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.plays[0].track.runnersAfter").value(nullValue()))
                    .andExpect(jsonPath("$.plays[0].track.onFirst").value(true))
                    .andExpect(jsonPath("$.plays[0].track.pitches", hasSize(4)));
        } finally {
            // 같은 DB를 쓰는 다른 테스트가 원래 공 기록을 보게 되돌린다
            PlayerGameTrack row = trackRows.findByPlayerIdAndGamePk(1, TRACKED_GAME).orElseThrow();
            row.update(original, Instant.parse("2026-11-01T11:00:00Z"));
            trackRows.save(row);
        }
    }

    @Test
    @DisplayName("공 기록이 저장돼 있지 않거나 읽을 수 없는 경기는 타석의 공 기록만 비우고 상세는 그대로 준다")
    void detailWithoutReadableTracksStillOpens() throws Exception {
        // given
        // 이 기능 전에 굳은 상세처럼 공 기록 줄이 없다
        PlayerGameTrack saved = trackRows.findByPlayerIdAndGamePk(1, 1001).orElseThrow();
        String original = saved.getPayload();
        trackRows.delete(saved);
        try {
            // when // then
            mockMvc.perform(get("/api/players/1/games/1001"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.plays", hasSize(4)))
                    .andExpect(jsonPath("$.plays[0].resultKo").value("홈런"))
                    .andExpect(jsonPath("$.plays[0].track").value(nullValue()));

            // given
            // 줄은 있는데 JSON이 깨졌다
            PlayerGameTrack broken = new PlayerGameTrack(1, 1001);
            broken.update("not json", Instant.parse("2026-11-01T11:00:00Z"));
            trackRows.save(broken);

            // when // then
            mockMvc.perform(get("/api/players/1/games/1001"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.plays", hasSize(4)))
                    .andExpect(jsonPath("$.plays[0].track").value(nullValue()));
        } finally {
            // 같은 DB를 쓰는 다른 테스트가 원래 공 기록을 보게 되돌린다
            trackRows.findByPlayerIdAndGamePk(1, 1001).ifPresent(trackRows::delete);
            PlayerGameTrack restored = new PlayerGameTrack(1, 1001);
            restored.update(original, Instant.parse("2026-11-01T11:00:00Z"));
            trackRows.save(restored);
        }
    }

    @Test
    @DisplayName("좌표가 없는 응답으로 받은 경기는 타석마다 공의 판정·구종·구속만 붙고 궤적은 비어 있다")
    void tracksWithoutCoordinatesCarryCallsOnly() throws Exception {
        // when // then
        // 경기 1001: 좌표를 남기지 않은 응답(playbyplay-823898.json). 홈런 타석의 다섯 번째 공이 너클 커브다
        mockMvc.perform(get("/api/players/1/games/1001"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.plays[0].track.pitches", hasSize(5)))
                .andExpect(jsonPath("$.plays[0].track.pitches[4].call").value("IN_PLAY"))
                .andExpect(jsonPath("$.plays[0].track.pitches[4].pitchKo").value("너클 커브"))
                .andExpect(jsonPath("$.plays[0].track.pitches[4].pitchKmh").value(131))
                .andExpect(jsonPath("$.plays[0].track.pitches[4].flight").value(nullValue()))
                .andExpect(jsonPath("$.plays[0].track.hitSpot").value(nullValue()));
    }

    @Test
    @DisplayName("마이너 경기는 상세는 있어도 영상이 없고 영상 목록을 묻지 않는다")
    void minorGameHasPlaysButNoVideos() throws Exception {
        // given
        long minorGame = firstMinorGame(5);
        int before = fakes.mlbCalls();

        // when // then
        mockMvc.perform(get("/api/players/5/games/" + minorGame))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.available").value(true))
                .andExpect(jsonPath("$.role").value("PITCHER"))
                .andExpect(jsonPath("$.clips").value(false))
                .andExpect(jsonPath("$.highlights", hasSize(0)));
        assertThat(fakes.mlbCalls()).isEqualTo(before);
        // 수집은 마이너 경기의 영상 목록을 묻지 않았다(타석별 기록만 한 번)
        assertThat(fakes.playByPlayAsked).containsOnlyOnce(minorGame);
        assertThat(fakes.contentAsked).doesNotContain(minorGame);
    }

    @Test
    @DisplayName("없는 경기나 없는 선수의 경기 상세를 열면 HTTP 404를 준다")
    void unknownGameOrPlayerIs404() throws Exception {
        // when // then
        mockMvc.perform(get("/api/players/1/games/999999")).andExpect(status().isNotFound());
        mockMvc.perform(get("/api/players/999/games/1001")).andExpect(status().isNotFound());
    }

    @Test
    @DisplayName("그 선수 기록이 없는 경기는 빈 상세를, 남의 마이너 경기는 404를 준다")
    void knownGameWithoutThatPlayersRecordIsUnavailable() throws Exception {
        // given
        // 2001은 김혜성·송성문 경기다(둘의 상세는 저장돼 있다). 이정후(1)는 그 경기에 기록이 없다
        assertThat(details.findByPlayerIdAndGamePk(2, 2001)).isPresent();
        int before = fakes.mlbCalls();

        // when // then
        mockMvc.perform(get("/api/players/1/games/2001"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.playerId").value(1))
                .andExpect(jsonPath("$.gamePk").value(2001))
                .andExpect(jsonPath("$.role").value("HITTER"))
                .andExpect(jsonPath("$.available").value(false))
                .andExpect(jsonPath("$.clips").value(false))
                .andExpect(jsonPath("$.plays", hasSize(0)))
                .andExpect(jsonPath("$.highlights", hasSize(0)));

        // when // then
        // 다른 선수의 마이너 경기도 그 선수 것이 아니면 모르는 경기다
        mockMvc.perform(get("/api/players/1/games/" + firstMinorGame(5))).andExpect(status().isNotFound());
        assertThat(fakes.mlbCalls()).isEqualTo(before);
    }

    @Test
    @DisplayName("아직 받지 못한 경기는 빈 상세를 주고 그 자리에서 MLB에 묻지 않는다")
    void detailNotIngestedYetIsUnavailableAndTheApiDoesNotFetchIt() throws Exception {
        // given
        // 수집이 받지 못한 경기(MLB 오류)에는 굳지 않은 '없음'만 남는다. API는 그 자리에서 받지 않고 '아직 없음'으로 답한다
        assertThat(details.findByPlayerIdAndGamePk(1, BROKEN_GAME))
                .hasValueSatisfying(row -> assertThat(row.isComplete()).isFalse());
        int before = fakes.mlbCalls();

        // when // then
        mockMvc.perform(get("/api/players/1/games/" + BROKEN_GAME))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.available").value(false))
                .andExpect(jsonPath("$.plays", hasSize(0)));
        assertThat(fakes.mlbCalls()).isEqualTo(before);
        // API 호출로는 달라지지 않는다: 수집이 남긴 굳지 않은 '없음' 그대로
        assertThat(details.findByPlayerIdAndGamePk(1, BROKEN_GAME))
                .hasValueSatisfying(row -> assertThat(row.isComplete()).isFalse());
    }

    private long firstMinorGame(long playerId) throws Exception {
        String body = mockMvc.perform(get("/api/players/" + playerId)).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        JsonNode minors = json.readTree(body).get("minorGames");
        assertThat(minors.isEmpty()).isFalse();
        return minors.get(0).get("gamePk").asLong();
    }

    /** 가짜 MLB(샘플 + 타석별 기록·영상 목록)와 가짜 Savant. 부른 수를 센다 */
    static class Fakes {
        static final String CLIP = "https://sporty-clips.mlb.com/test.mp4";
        final List<Long> playByPlayAsked = new ArrayList<>();
        final List<Long> contentAsked = new ArrayList<>();
        final List<String> savantAsked = Collections.synchronizedList(new ArrayList<>());
        /** 설정하면 가짜 Savant가 들어온 것을 알리고(entered) 풀릴 때까지(hold) 붙잡는다 */
        volatile CountDownLatch entered;
        volatile CountDownLatch hold;

        int mlbCalls() {
            return playByPlayAsked.size() + contentAsked.size();
        }
    }

    @TestConfiguration
    static class Scenario {

        private static final JsonMapper JSON = JsonMapper.builder().build();

        @Bean
        Fakes fakes() {
            return new Fakes();
        }

        @Bean
        @Primary
        Clock fixedClock() {
            return Clock.fixed(Instant.parse("2026-11-01T11:00:00Z"), ZoneOffset.UTC);
        }

        @Bean
        @Primary
        MlbClient detailClient(JsonMapper jsonMapper, Fakes fakes) {
            return new SampleMlbClient(jsonMapper) {
                @Override
                public MlbPlayByPlay getPlayByPlay(long gamePk) {
                    fakes.playByPlayAsked.add(gamePk);
                    if (gamePk == BROKEN_GAME) {
                        throw new MlbApiException("MLB request failed: test", null);
                    }
                    return read(gamePk == TRACKED_GAME ? "playbyplay-823471.json" : "playbyplay-823898.json",
                            MlbPlayByPlay.class);
                }

                @Override
                public MlbGameContent getGameContent(long gamePk) {
                    fakes.contentAsked.add(gamePk);
                    return read("content-823898.json", MlbGameContent.class);
                }
            };
        }

        @Bean
        @Primary
        PlayVideoFinder fakeSavant(Fakes fakes) {
            return playId -> {
                fakes.savantAsked.add(playId);
                CountDownLatch hold = fakes.hold;
                if (hold != null) {
                    fakes.entered.countDown();
                    try {
                        hold.await(10, TimeUnit.SECONDS);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                }
                return new PlayVideoFinder.Lookup(true, Optional.of(Fakes.CLIP));
            };
        }

        private static <T> T read(String name, Class<T> type) {
            try (InputStream in = new ClassPathResource("mlb/" + name).getInputStream()) {
                return JSON.readValue(in, type);
            } catch (IOException e) {
                throw new IllegalStateException(e);
            }
        }
    }
}
