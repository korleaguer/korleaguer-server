package com.korleaguer.ingest;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.korleaguer.api.OpenApiSpec;
import com.korleaguer.config.ResponseCaches;
import com.korleaguer.domain.Account;
import com.korleaguer.domain.AccountRepository;
import com.korleaguer.domain.AdminAudit;
import com.korleaguer.domain.AdminAuditRepository;
import com.korleaguer.domain.IngestKind;
import com.korleaguer.domain.IngestLog;
import com.korleaguer.domain.IngestLogRepository;
import com.korleaguer.domain.IngestStatus;
import com.korleaguer.domain.MlbAsk;
import com.korleaguer.domain.MlbAskRepository;
import com.korleaguer.domain.Photo;
import com.korleaguer.domain.PhotoRepository;
import com.korleaguer.member.AdminSessionCookies;
import com.korleaguer.photo.PhotoSources;
import com.korleaguer.support.CommittedDbTest;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.cache.CacheManager;
import org.springframework.data.domain.Sort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.session.Session;
import org.springframework.session.SessionRepository;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * 관리자 수집·데이터 운영 API(/api/admin/ingest/**, 이슈 #529). 실제 필터(권한·작업 기록)·세션 저장소·DB·수집 서비스를 지난다.
 * 수집 실행은 뒤에서 돌므로 수집 기록이 끝날 때까지 기다려 본다. 데이터는 샘플(MLB를 부르지 않는다)이다.
 * 기록이 실제로 남는지가 핵심이라 되돌리지 않는 DB를 쓴다. 계정·세션·작업 기록·사진 표는 샘플 줄이 없어 통째로 비우고,
 * 샘플 줄이 있는 수집 기록과 MLB 물음 표시는 이 클래스가 만든 줄만 앞뒤로 지운다.
 */
@CommittedDbTest
@AutoConfigureMockMvc
class AdminIngestApiTest {

    /** 이 클래스가 만든 수집 기록의 message 앞부분. 샘플 수집이 남기는 기록과 겹치지 않는다 */
    private static final String MARK = "수집관리시험";
    /** 이 클래스가 만드는 MLB 물음 표시의 열쇠(샘플 시즌 2026과 겹치지 않는 연도) */
    private static final String ASK_KEY = "1999";
    /** 종류마다 표시를 하나씩 넣는 테스트의 열쇠 */
    private static final String EVERY_SUBJECT_KEY = "spec-1999";

    private final ObjectMapper json = new ObjectMapper();
    private final List<Long> ownRunIds = new ArrayList<>();

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private AccountRepository accounts;

    @Autowired
    private AdminAuditRepository audits;

    @Autowired
    private IngestLogRepository ingestLogs;

    @Autowired
    private MlbAskRepository mlbAsks;

    @Autowired
    private PhotoRepository photos;

    @Autowired
    private PhotoSources photoSources;

    @Autowired
    private IngestLock ingestLock;

    @Autowired
    private CacheManager cacheManager;

    @Autowired
    private SessionRepository<? extends Session> sessions;

    @Autowired
    private JdbcTemplate jdbc;

    @BeforeEach
    void clear() {
        removeOwnRows();
    }

    @AfterEach
    void removeOwnRows() {
        audits.deleteAllInBatch();
        accounts.deleteAll();
        jdbc.update("delete from SPRING_SESSION");
        photos.deleteAllInBatch();
        jdbc.update("delete from ingest_log where message like ?", MARK + "%");
        ownRunIds.forEach(ingestLogs::deleteById);
        ownRunIds.clear();
        jdbc.update("delete from mlb_ask where subject = ? and ask_key = ?", MlbAsk.Subject.SEASON_DATES.name(), ASK_KEY);
        jdbc.update("delete from mlb_ask where ask_key = ?", EVERY_SUBJECT_KEY);
    }

    @Test
    @DisplayName("로그인하지 않으면 401, 관리자가 아니면 403이고 캐시도 비우지 않는다")
    void onlyAdminsGetIn() throws Exception {
        // given
        Cookie member = AdminSessionCookies.signedIn(sessions, newAccount("member", false));
        cacheManager.getCache(ResponseCaches.HOME_CACHE).put("시험", "남아야 함");

        // when // then
        assertThat(status(get("/api/admin/ingest/runs"))).isEqualTo(401);
        assertThat(status(post("/api/admin/ingest/caches/clear").cookie(member))).isEqualTo(403);
        assertThat(cacheManager.getCache(ResponseCaches.HOME_CACHE).get("시험")).isNotNull();
        assertThat(audits.count()).isZero();
        cacheManager.getCache(ResponseCaches.HOME_CACHE).evict("시험");
    }

    @Test
    @DisplayName("수집 기록은 늦게 시작한 순으로 오고 끝나지 않은 수집은 끝난 시각·요청 수가 비어 있다")
    void runsAreLatestFirst() throws Exception {
        // given
        Cookie admin = admin();
        Instant far = Instant.parse("2099-01-01T00:00:00Z"); // 샘플 수집 기록보다 늦게: 맨 앞에 온다
        IngestLog finished = IngestLog.start(IngestKind.SEASON, far);
        finished.finish(IngestStatus.FAILED, MARK + " 실패", 7, far.plusSeconds(30));
        ingestLogs.save(finished);
        IngestLog running = ingestLogs.save(IngestLog.start(IngestKind.PLAYERS, far.plusSeconds(60)));
        jdbc.update("update ingest_log set message = ? where id = ?", MARK + " 도는 중", running.getId());

        // when
        JsonNode body = read(get("/api/admin/ingest/runs").cookie(admin), 200);

        // then
        assertThat(body.path("running").asBoolean()).isFalse();
        JsonNode first = body.path("runs").get(0);
        JsonNode second = body.path("runs").get(1);
        assertThat(first.path("kind").asText()).isEqualTo("PLAYERS");
        assertThat(first.path("status").asText()).isEqualTo("RUNNING");
        assertThat(first.path("finishedAt").isNull()).isTrue();
        assertThat(first.path("requestsUsed").isNull()).isTrue();
        assertThat(second.path("status").asText()).isEqualTo("FAILED");
        assertThat(second.path("message").asText()).isEqualTo(MARK + " 실패");
        assertThat(second.path("requestsUsed").asInt()).isEqualTo(7);
        assertThat(body.path("runs").size()).isLessThanOrEqualTo(50);
        assertThat(mismatches("/api/admin/ingest/runs", "get", 200, body)).isEmpty();
    }

    @Test
    @DisplayName("경기 다시 받기를 누르면 바로 202로 답하고 수집은 뒤에서 돌아 기록에 남는다")
    void gamesRunInTheBackground() throws Exception {
        // given
        Cookie admin = admin();
        Instant before = Instant.now().minusSeconds(1);

        // when
        JsonNode started = read(post("/api/admin/ingest/runs/games").param("date", "2026-09-26").cookie(admin), 202);

        // then
        assertThat(started.path("kind").asText()).isEqualTo("GAMES");
        assertThat(mismatches("/api/admin/ingest/runs/games", "post", 202, started)).isEmpty();
        IngestLog run = awaitFinished(IngestKind.GAMES, before);
        assertThat(run.getStatus()).isEqualTo(IngestStatus.SUCCESS);
        AdminAudit audit = firstAudit();
        assertThat(audit.getStatus()).isEqualTo(202);
        assertThat(audit.getDetail()).isEqualTo("수집 실행: 2026-09-26(미국 날짜)와 전날 경기 다시 받기");
    }

    @Test
    @DisplayName("다른 수집이 도는 중에 실행을 누르면 409를 주고 수집을 돌리지 않으며 그 시도는 기록에 남는다")
    void runIsConflictWhileAnotherIngestRuns() throws Exception {
        // given
        Cookie admin = admin();
        CountDownLatch held = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        Thread other = holdIngestLock(held, release);
        assertThat(held.await(5, TimeUnit.SECONDS)).isTrue();
        long logsBefore = ingestLogs.count();

        try {
            // when
            JsonNode runs = read(get("/api/admin/ingest/runs").cookie(admin), 200);
            MockHttpServletResponse response = mockMvc.perform(post("/api/admin/ingest/runs/catch-up").cookie(admin))
                    .andReturn().getResponse();

            // then
            assertThat(runs.path("running").asBoolean()).isTrue();
            assertThat(response.getStatus()).isEqualTo(409);
            assertThat(response.getContentAsString()).isEqualTo("{\"error\":\"ingest already running\"}");
            Thread.sleep(200); // 뒤에서 돌았다면 기록이 생겼을 시간
            assertThat(ingestLogs.count()).isEqualTo(logsBefore);
            AdminAudit audit = firstAudit();
            assertThat(audit.getStatus()).isEqualTo(409);
            assertThat(audit.getDetail()).isEqualTo("수집 실행: 따라잡기 한 번");
        } finally {
            release.countDown();
            other.join(5_000);
        }
    }

    @Test
    @DisplayName("시즌 다시 받기는 2000~2100 시즌만 받고 그 밖은 400이다")
    void seasonRangeIs2000To2100() throws Exception {
        // given
        Cookie admin = admin();
        CountDownLatch held = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        Thread other = holdIngestLock(held, release); // 잠금을 잡아 둬 받는 시즌이어도 수집은 돌지 않는다(409)
        assertThat(held.await(5, TimeUnit.SECONDS)).isTrue();
        long logsBefore = ingestLogs.count();

        try {
            // when // then
            assertThat(status(post("/api/admin/ingest/runs/season").param("season", "1999").cookie(admin))).isEqualTo(400);
            assertThat(status(post("/api/admin/ingest/runs/season").param("season", "2000").cookie(admin))).isEqualTo(409);
            assertThat(status(post("/api/admin/ingest/runs/season").param("season", "2100").cookie(admin))).isEqualTo(409);
            assertThat(status(post("/api/admin/ingest/runs/season").param("season", "2101").cookie(admin))).isEqualTo(400);
            assertThat(ingestLogs.count()).isEqualTo(logsBefore);
        } finally {
            release.countDown();
            other.join(5_000);
        }
    }

    @Test
    @DisplayName("사진 목록은 못 받은 사진, 주소가 바뀐 사진, 받아 둔 사진 순이고 선수 이름이 붙는다")
    void photosAreMostUrgentFirst() throws Exception {
        // given
        Cookie admin = admin();
        List<Map.Entry<String, String>> listed = photoSources.all().entrySet().stream()
                .filter(e -> e.getKey().startsWith("mlb-"))
                .toList();
        assertThat(listed).hasSizeGreaterThanOrEqualTo(3); // 명단 선수의 MLB 사진
        Map.Entry<String, String> stored = listed.get(0);
        Map.Entry<String, String> moved = listed.get(1);
        save(stored.getKey(), stored.getValue(), Instant.parse("2026-11-01T00:00:00Z"));
        save(moved.getKey(), "https://img.example.com/old/" + moved.getKey(), Instant.parse("2026-10-01T00:00:00Z"));

        // when
        JsonNode body = read(get("/api/admin/ingest/photos").cookie(admin), 200);

        // then
        List<String> states = new ArrayList<>();
        body.path("photos").forEach(p -> states.add(p.path("state").asText()));
        assertThat(states).containsOnly("MISSING", "SOURCE_CHANGED", "STORED");
        assertThat(states.indexOf("SOURCE_CHANGED")).isEqualTo(states.lastIndexOf("MISSING") + 1);
        assertThat(states.getLast()).isEqualTo("STORED");
        JsonNode last = body.path("photos").get(states.size() - 1);
        assertThat(last.path("key").asText()).isEqualTo(stored.getKey());
        assertThat(last.path("playerName").asText()).isEqualTo(photoSources.owner(stored.getKey()).orElseThrow());
        assertThat(last.path("fetchedAt").asText()).isEqualTo("2026-11-01T00:00:00Z");
        assertThat(body.path("photos").get(0).path("fetchedAt").isNull()).isTrue();
        assertThat(body.findValuesAsText("key")).noneMatch(key -> key.startsWith("career-")); // 우리 편집본은 받지 않는다
        assertThat(mismatches("/api/admin/ingest/photos", "get", 200, body)).isEmpty();
    }

    @Test
    @DisplayName("사진 다시 받기는 결과를 주고 기록에 남기며, 목록에 없거나 우리 편집본인 사진은 404다")
    void refetchTellsTheResult() throws Exception {
        // given
        Cookie admin = admin();
        String key = photoSources.all().keySet().stream().filter(k -> k.startsWith("mlb-")).findFirst().orElseThrow();
        String bundled = photoSources.all().keySet().stream().filter(k -> k.startsWith("career-")).findFirst()
                .orElseThrow();

        // when
        JsonNode body = read(post("/api/admin/ingest/photos/" + key + "/refetch").cookie(admin), 200);

        // then
        assertThat(body.path("key").asText()).isEqualTo(key);
        assertThat(body.path("result").asText()).isEqualTo("FAILED"); // 샘플 데이터는 사진을 받지 않는다
        assertThat(mismatches("/api/admin/ingest/photos/{key}/refetch", "post", 200, body)).isEmpty();
        assertThat(firstAudit().getDetail())
                .isEqualTo("사진 다시 받기: " + photoSources.owner(key).orElseThrow() + " " + key + " → FAILED");
        assertThat(status(post("/api/admin/ingest/photos/mlb-1/refetch").cookie(admin))).isEqualTo(404);
        assertThat(status(post("/api/admin/ingest/photos/" + bundled + "/refetch").cookie(admin))).isEqualTo(404);
    }

    @Test
    @DisplayName("캐시 비우기를 누르면 화면 응답 캐시가 비고 기록에 남는다")
    void clearCachesEmptiesResponseCaches() throws Exception {
        // given
        Cookie admin = admin();
        cacheManager.getCache(ResponseCaches.HOME_CACHE).put("시험", "지워져야 함");
        cacheManager.getCache(ResponseCaches.PLAYER_CACHE).put("시험", "지워져야 함");

        // when
        JsonNode body = read(post("/api/admin/ingest/caches/clear").cookie(admin), 200);

        // then
        assertThat(cacheManager.getCache(ResponseCaches.HOME_CACHE).get("시험")).isNull();
        assertThat(cacheManager.getCache(ResponseCaches.PLAYER_CACHE).get("시험")).isNull();
        assertThat(body.path("caches").size()).isEqualTo(ResponseCaches.ALL.size());
        assertThat(firstAudit().getDetail()).isEqualTo("화면 응답 캐시 비우기");
    }

    @Test
    @DisplayName("MLB 물음 표시의 모든 종류가 응답 명세의 값 목록에 있다")
    void everyAskSubjectIsListedInTheSpec() throws Exception {
        // given
        // 명세의 값 목록은 손으로 적는다(AdminIngest.MlbAsk). 종류를 더하고 목록을 빠뜨리면 명세에 없는 값이 응답에 나온다
        Cookie admin = admin();
        for (MlbAsk.Subject subject : MlbAsk.Subject.values()) {
            mlbAsks.markAsked(subject, EVERY_SUBJECT_KEY, Instant.parse("2099-01-01T00:00:00Z"));
        }

        // when
        JsonNode listed = read(get("/api/admin/ingest/mlb-asks").cookie(admin), 200);

        // then
        List<String> subjects = new ArrayList<>();
        listed.path("asks").forEach(ask -> {
            if (EVERY_SUBJECT_KEY.equals(ask.path("askKey").asText())) {
                subjects.add(ask.path("subject").asText());
            }
        });
        assertThat(subjects).hasSize(MlbAsk.Subject.values().length);
        assertThat(mismatches("/api/admin/ingest/mlb-asks", "get", 200, listed)).isEmpty();
    }

    @Test
    @DisplayName("MLB 물음 표시를 지우면 표에서 사라지고 기록에 남으며, 없는 표시를 지우면 404다")
    void forgettingAnAskRemovesTheMark() throws Exception {
        // given
        Cookie admin = admin();
        mlbAsks.markAsked(MlbAsk.Subject.SEASON_DATES, ASK_KEY, Instant.parse("2099-01-01T00:00:00Z"));
        long id = mlbAsks.findBySubjectAndAskKey(MlbAsk.Subject.SEASON_DATES, ASK_KEY).orElseThrow().getId();

        // when
        JsonNode listed = read(get("/api/admin/ingest/mlb-asks").cookie(admin), 200);
        int deleted = status(delete("/api/admin/ingest/mlb-asks/" + id).cookie(admin));

        // then
        JsonNode first = listed.path("asks").get(0); // 가장 늦게 물은 표시가 맨 앞
        assertThat(first.path("id").asLong()).isEqualTo(id);
        assertThat(first.path("subject").asText()).isEqualTo("SEASON_DATES");
        assertThat(first.path("askKey").asText()).isEqualTo(ASK_KEY);
        assertThat(mismatches("/api/admin/ingest/mlb-asks", "get", 200, listed)).isEmpty();
        assertThat(deleted).isEqualTo(204);
        assertThat(mlbAsks.findById(id)).isEmpty();
        assertThat(firstAudit().getDetail()).isEqualTo("MLB 물음 표시 지우기: SEASON_DATES " + ASK_KEY);
        assertThat(status(delete("/api/admin/ingest/mlb-asks/" + id).cookie(admin))).isEqualTo(404);
    }

    @Test
    @DisplayName("서버 정보는 데이터 출처와 주기 작업 넷을 주고, 켜진 작업만 다음 실행 시각이 있다")
    void serverTellsSchedules() throws Exception {
        // given
        Cookie admin = admin();
        Instant before = Instant.now();

        // when
        JsonNode body = read(get("/api/admin/ingest/server").cookie(admin), 200);

        // then
        assertThat(body.path("dataMode").asText()).isEqualTo("sample");
        assertThat(body.path("ingestRunning").asBoolean()).isFalse();
        assertThat(Instant.parse(body.path("startedAt").asText())).isBefore(before);
        assertThat(body.path("schedules").findValuesAsText("name")).containsExactly("INGEST", "NEWS", "PHOTOS", "SESSIONS");
        JsonNode ingest = body.path("schedules").get(0);
        assertThat(ingest.path("enabled").asBoolean()).isFalse(); // 테스트 설정은 스케줄 수집을 끈다
        assertThat(ingest.path("nextRunAt").isNull()).isTrue();
        JsonNode sessionsJob = body.path("schedules").get(3);
        assertThat(sessionsJob.path("enabled").asBoolean()).isTrue();
        assertThat(sessionsJob.path("cron").asText()).isEqualTo("0 */5 * * * *");
        Instant next = Instant.parse(sessionsJob.path("nextRunAt").asText());
        Instant now = Instant.parse(body.path("now").asText());
        long fiveMinutes = Duration.ofMinutes(5).toSeconds();
        assertThat(next).isEqualTo(Instant.ofEpochSecond((now.getEpochSecond() / fiveMinutes + 1) * fiveMinutes)); // 서버 시각 다음 5분 정각
        assertThat(mismatches("/api/admin/ingest/server", "get", 200, body)).isEmpty();
    }

    /** 수집 잠금을 잡은 채 release까지 멈춰 서 있는 다른 수집. 잠금을 잡으면 held를 내린다 */
    private Thread holdIngestLock(CountDownLatch held, CountDownLatch release) {
        Thread other = new Thread(() -> {
            ingestLock.acquire();
            try {
                held.countDown();
                release.await(5, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } finally {
                ingestLock.release();
            }
        });
        other.start();
        return other;
    }

    /** 가장 먼저 남은 작업 기록 */
    private AdminAudit firstAudit() {
        return audits.findAll(Sort.by("id")).getFirst();
    }

    private Cookie admin() {
        return AdminSessionCookies.signedIn(sessions, newAccount("admin", true));
    }

    private long newAccount(String subject, boolean admin) {
        Account account = new Account(Account.Provider.KAKAO, subject, Instant.now());
        if (admin) {
            account.grantAdmin();
        }
        return accounts.save(account).getId();
    }

    private void save(String key, String source, Instant at) {
        Photo photo = new Photo(key);
        byte[] body = key.getBytes(StandardCharsets.UTF_8);
        photo.replace(source, "image/webp", body, "sha-" + key, null, null, at);
        photos.save(photo);
    }

    /** 뒤에서 돈 그 종류 수집이 끝날 때까지 기다린다(10초까지). 이 클래스가 만든 기록으로 적어 두고 뒤에서 지운다 */
    private IngestLog awaitFinished(IngestKind kind, Instant since) throws InterruptedException {
        for (int i = 0; i < 100; i++) {
            IngestLog found = ingestLogs.findTop50ByOrderByStartedAtDescIdDesc().stream()
                    .filter(log -> log.getKind() == kind && !log.getStartedAt().isBefore(since))
                    .findFirst().orElse(null);
            if (found != null) {
                ownRunIds.add(found.getId());
                if (found.getStatus() != IngestStatus.RUNNING) {
                    return found;
                }
                ownRunIds.remove(found.getId());
            }
            Thread.sleep(100);
        }
        throw new AssertionError(kind + " ingest did not finish in 10 seconds");
    }

    private int status(MockHttpServletRequestBuilder request) throws Exception {
        return mockMvc.perform(request).andReturn().getResponse().getStatus();
    }

    private JsonNode read(MockHttpServletRequestBuilder request, int expectedStatus) throws Exception {
        MockHttpServletResponse response = mockMvc.perform(request).andReturn().getResponse();
        assertThat(response.getStatus()).isEqualTo(expectedStatus);
        return json.readTree(response.getContentAsByteArray());
    }

    private List<String> mismatches(String path, String method, int status, JsonNode body) throws Exception {
        JsonNode spec = json.readTree(Files.readString(OpenApiSpec.FILE));
        return OpenApiSpec.mismatches(spec, path, method, status, body);
    }
}
