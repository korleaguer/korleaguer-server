package com.korleaguer.ingest;

import com.korleaguer.config.DataMode;
import com.korleaguer.config.ResponseCaches;
import com.korleaguer.domain.AdminAudit;
import com.korleaguer.domain.IngestKind;
import com.korleaguer.domain.IngestLog;
import com.korleaguer.domain.IngestLogRepository;
import com.korleaguer.domain.MlbAsk;
import com.korleaguer.domain.MlbAskRepository;
import com.korleaguer.domain.PhotoRepository;
import com.korleaguer.photo.PhotoSources;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.info.BuildProperties;
import org.springframework.core.env.Environment;
import org.springframework.data.domain.Sort;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.scheduling.support.CronExpression;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.lang.management.ManagementFactory;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.Collectors;

/**
 * 관리자 수집·데이터 운영(이슈 #529). 웹 서버가 관리자의 세션 쿠키를 넘겨 부른다. /api/admin/** 아래라 권한 검사(관리자가
 * 아니면 403, 로그인 안 했으면 401)와 작업 기록(바꾸는 요청마다 admin_audit 한 줄)이 member 모듈에서 저절로 걸린다.
 * 바꾸는 요청은 작업 기록에 사람이 읽을 설명({@link AdminAudit#DETAIL})을 붙인다.
 * <p>
 * 스크립트용 관리 주소(AdminController, /admin/**, X-Admin-Token)는 그대로 둔다. 그쪽은 수집이 끝날 때까지 기다렸다 답하지만,
 * 여기서는 웹 요청을 붙잡지 않게 수집을 뒤(ingestExecutor)에서 돌리고 바로 202로 답한다(시즌 다시 받기는 MLB 요청 1초 1회라
 * 몇 분 걸린다). 진행과 결과는 수집 기록(GET /runs)에 RUNNING 줄로 나타났다가 끝나면 바뀐다.
 */
@RestController
@RequestMapping("/api/admin/ingest")
class AdminIngestController {

    private static final Logger log = LoggerFactory.getLogger(AdminIngestController.class);

    private final IngestService ingestService;
    private final IngestLock ingestLock;
    private final IngestLogRepository ingestLogs;
    private final PhotoStore photoStore;
    private final PhotoSources photoSources;
    private final PhotoRepository photos;
    private final MlbAskRepository mlbAsks;
    private final ResponseCaches responseCaches;
    private final ExecutorService executor;
    private final DataMode dataMode;
    private final Environment environment;
    private final ObjectProvider<BuildProperties> build;
    private final Clock clock;

    AdminIngestController(IngestService ingestService, IngestLock ingestLock, IngestLogRepository ingestLogs,
                          PhotoStore photoStore, PhotoSources photoSources, PhotoRepository photos,
                          MlbAskRepository mlbAsks, ResponseCaches responseCaches,
                          @Qualifier("ingestExecutor") ExecutorService executor, DataMode dataMode,
                          Environment environment, ObjectProvider<BuildProperties> build, Clock clock) {
        this.ingestService = ingestService;
        this.ingestLock = ingestLock;
        this.ingestLogs = ingestLogs;
        this.photoStore = photoStore;
        this.photoSources = photoSources;
        this.photos = photos;
        this.mlbAsks = mlbAsks;
        this.responseCaches = responseCaches;
        this.executor = executor;
        this.dataMode = dataMode;
        this.environment = environment;
        this.build = build;
        this.clock = clock;
    }

    // 메서드 이름은 응답 명세의 작업 이름(operationId)이 된다. 다른 컨트롤러와 겹치면 그쪽 이름이 players_1처럼 밀려서
    // 관리자 쪽은 겹치지 않는 이름(ingest…, start…)을 쓴다

    /** 최근 수집 기록 50개(늦게 시작한 순)와 지금 도는 중인지 */
    @GetMapping("/runs")
    AdminIngest.Runs ingestRuns() {
        return new AdminIngest.Runs(ingestLock.running(),
                ingestLogs.findTop50ByOrderByStartedAtDescIdDesc().stream().map(AdminIngestController::run).toList());
    }

    /** 명단 선수의 프로필·지금 팀·단계·이동 기록을 오늘 이미 받았어도 다시 받는다 */
    @PostMapping("/runs/players")
    @ApiResponse(responseCode = "202")
    @ApiResponse(responseCode = "409", description = "다른 수집이 도는 중이다", content = @Content)
    ResponseEntity<AdminIngest.Started> startPlayers(HttpServletRequest request) {
        return start(request, IngestKind.PLAYERS, "선수 정보 다시 받기", ingestService::syncPlayers);
    }

    /** 명단 선수 전원의 한 시즌을 다시 받는다 */
    @PostMapping("/runs/season")
    @ApiResponse(responseCode = "202")
    @ApiResponse(responseCode = "409", description = "다른 수집이 도는 중이다", content = @Content)
    ResponseEntity<AdminIngest.Started> startSeason(@RequestParam @Min(2000) @Max(2100) int season,
                                               HttpServletRequest request) {
        return start(request, IngestKind.SEASON, season + " 시즌 다시 받기", () -> ingestService.ingestSeason(season));
    }

    /** 미국 날짜 date와 그 전날의 우리 팀 경기를 다시 받는다 */
    @PostMapping("/runs/games")
    @ApiResponse(responseCode = "202")
    @ApiResponse(responseCode = "409", description = "다른 수집이 도는 중이다", content = @Content)
    ResponseEntity<AdminIngest.Started> startGames(@RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date,
                                              HttpServletRequest request) {
        return start(request, IngestKind.GAMES, date + "(미국 날짜)와 전날 경기 다시 받기",
                () -> ingestService.ingestGames(date));
    }

    /** 스케줄이 하는 따라잡기를 지금 한 번 돈다(경기 갱신 포함) */
    @PostMapping("/runs/catch-up")
    @ApiResponse(responseCode = "202")
    @ApiResponse(responseCode = "409", description = "다른 수집이 도는 중이다", content = @Content)
    ResponseEntity<AdminIngest.Started> startCatchUp(HttpServletRequest request) {
        return start(request, IngestKind.SCHEDULED, "따라잡기 한 번", () -> ingestService.catchUp(true));
    }

    /**
     * 수집을 뒤에서 돌린다. 이미 도는 중이면 409. 잠금은 수집을 도는 스레드가 잡으므로, 여기서 본 뒤 뒤에서 잡기 전 그 짧은 사이에
     * 스케줄 수집이 먼저 잡으면 이 수집은 돌지 않고 로그만 남는다(수집 기록에 줄이 생기지 않는다)
     */
    private ResponseEntity<AdminIngest.Started> start(HttpServletRequest request, IngestKind kind, String detail,
                                                      Supplier<IngestLog> ingest) {
        request.setAttribute(AdminAudit.DETAIL, "수집 실행: " + detail);
        if (ingestLock.running()) {
            throw new IngestAlreadyRunningException();
        }
        executor.execute(() -> {
            try {
                ingest.get();
            } catch (IngestAlreadyRunningException e) {
                log.info("admin ingest {} skipped: another ingest started first", kind);
            } catch (RuntimeException e) {
                log.error("admin ingest {} failed", kind, e);
            }
        });
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(new AdminIngest.Started(kind.name()));
    }

    /** 원본에서 받는 사진 목록(우리 편집본은 빼고). 받을 것이 급한 순 */
    @GetMapping("/photos")
    AdminIngest.Photos ingestPhotos() {
        Map<String, PhotoRepository.StoredInfo> stored = photos.findAllInfo().stream()
                .collect(Collectors.toMap(PhotoRepository.StoredInfo::getPhotoKey, Function.identity()));
        List<AdminIngest.Photo> list = photoSources.all().entrySet().stream()
                .filter(e -> !PhotoSources.bundled(e.getValue()))
                .map(e -> photo(e.getKey(), e.getValue(), stored.get(e.getKey())))
                .sorted(Comparator.comparingInt((AdminIngest.Photo p) -> urgency(p.state()))
                        .thenComparing(AdminIngest.Photo::fetchedAt, Comparator.nullsFirst(Comparator.naturalOrder())))
                .toList();
        return new AdminIngest.Photos(list);
    }

    private AdminIngest.Photo photo(String key, String source, PhotoRepository.@Nullable StoredInfo info) {
        String owner = photoSources.owner(key).orElse(null);
        if (info == null) {
            return new AdminIngest.Photo(key, owner, "MISSING", null, null);
        }
        String state = source.equals(info.getSourceUrl()) ? "STORED" : "SOURCE_CHANGED";
        return new AdminIngest.Photo(key, owner, state, info.getFetchedAt(), info.getCheckedAt());
    }

    private static int urgency(String state) {
        return switch (state) {
            case "MISSING" -> 0;
            case "SOURCE_CHANGED" -> 1;
            default -> 2;
        };
    }

    /**
     * 사진 한 장을 지금 원본에서 다시 받는다(사진 사이트 예절은 주기 작업과 같다). 새 그림으로 바뀌면 화면 응답 캐시를 비워
     * 사진 주소의 버전(?v=)이 바로 바뀌게 한다. 목록에 없거나 우리 편집본이면 404
     */
    @PostMapping("/photos/{key}/refetch")
    @ApiResponse(responseCode = "200")
    @ApiResponse(responseCode = "404", description = "원본에서 받는 사진 목록에 없다", content = @Content)
    ResponseEntity<AdminIngest.PhotoRefetch> refetchPhoto(@PathVariable String key, HttpServletRequest request) {
        String owner = photoSources.owner(key).map(name -> name + " ").orElse("");
        request.setAttribute(AdminAudit.DETAIL, "사진 다시 받기: " + owner + key);
        PhotoStore.Refetch result = photoStore.refetch(key);
        if (result == PhotoStore.Refetch.NOT_LISTED || result == PhotoStore.Refetch.BUNDLED) {
            return ResponseEntity.notFound().build();
        }
        request.setAttribute(AdminAudit.DETAIL, "사진 다시 받기: " + owner + key + " → " + result.name());
        if (result == PhotoStore.Refetch.SAVED) {
            responseCaches.clearAll("관리자 사진 다시 받기 " + key);
        }
        return ResponseEntity.ok(new AdminIngest.PhotoRefetch(key, result.name()));
    }

    /** 화면 응답 캐시를 모두 비운다(다시 채우기는 뒤에서 한다) */
    @PostMapping("/caches/clear")
    AdminIngest.CachesCleared clearCaches(HttpServletRequest request) {
        request.setAttribute(AdminAudit.DETAIL, "화면 응답 캐시 비우기");
        responseCaches.clearAll("관리자 캐시 비우기");
        return new AdminIngest.CachesCleared(ResponseCaches.ALL);
    }

    /** 수집기가 MLB에 '오늘 이미 물었다'고 적어 둔 표시(늦게 물은 순) */
    @GetMapping("/mlb-asks")
    AdminIngest.MlbAsks mlbAsks() {
        return new AdminIngest.MlbAsks(mlbAsks.findAll(Sort.by(Sort.Order.desc("askedAt"), Sort.Order.asc("id"))).stream()
                .map(ask -> new AdminIngest.MlbAsk(ask.getId(), ask.getSubject().name(), ask.getAskKey(),
                        ask.getAskedAt()))
                .toList());
    }

    /** 표시 한 줄을 지운다. 다음 따라잡기가 그것을 MLB에 한 번 더 묻는다. 없으면 404 */
    @DeleteMapping("/mlb-asks/{id}")
    @ApiResponse(responseCode = "204", content = @Content)
    @ApiResponse(responseCode = "404", description = "그 표시가 없다", content = @Content)
    ResponseEntity<Void> forgetMlbAsk(@PathVariable long id, HttpServletRequest request) {
        request.setAttribute(AdminAudit.DETAIL, "MLB 물음 표시 지우기: " + id);
        MlbAsk ask = mlbAsks.findById(id).orElse(null);
        if (ask == null) {
            return ResponseEntity.notFound().build();
        }
        request.setAttribute(AdminAudit.DETAIL, "MLB 물음 표시 지우기: " + ask.getSubject().name()
                + (ask.getAskKey() == null ? "" : " " + ask.getAskKey()));
        mlbAsks.delete(ask);
        return ResponseEntity.noContent().build();
    }

    /** 이 서버 정보: 커밋, 뜬 시각, 데이터 출처, 수집 중인지, 주기 작업 넷의 다음 실행 */
    @GetMapping("/server")
    AdminIngest.Server serverInfo() {
        Instant now = clock.instant();
        BuildProperties properties = build.getIfAvailable();
        return new AdminIngest.Server(properties == null ? null : properties.get("commit"),
                Instant.ofEpochMilli(ManagementFactory.getRuntimeMXBean().getStartTime()), dataMode.value(),
                ingestLock.running(), List.of(
                        schedule("INGEST", "korleaguer.ingest.schedule-enabled", "korleaguer.ingest.cron", ZoneOffset.UTC, now),
                        schedule("NEWS", "korleaguer.news.enabled", "korleaguer.news.cron", ZoneOffset.UTC, now),
                        schedule("PHOTOS", "korleaguer.photos.enabled", "korleaguer.photos.cron", ZoneOffset.UTC, now),
                        // Spring Session의 정리 작업은 zone 없이 JVM 기본 시간대로 돈다
                        schedule("SESSIONS", null, "spring.session.jdbc.cleanup-cron", ZoneId.systemDefault(), now)),
                now);
    }

    /** 켜는 설정이 true(없으면 늘 켜짐)이고 도는 때가 적혀 있으면 다음 실행 시각을 센다(그 작업이 쓰는 시간대 기준) */
    private AdminIngest.Schedule schedule(String name, @Nullable String enabledKey, String cronKey, ZoneId zone,
                                          Instant now) {
        String cron = environment.getProperty(cronKey, "");
        boolean enabled = !cron.isBlank()
                && (enabledKey == null || environment.getProperty(enabledKey, Boolean.class, false));
        Instant next = null;
        if (enabled && CronExpression.isValidExpression(cron)) {
            ZonedDateTime at = CronExpression.parse(cron).next(now.atZone(zone));
            next = at == null ? null : at.toInstant();
        }
        return new AdminIngest.Schedule(name, enabled, cron, next);
    }

    /** 수집이 이미 도는 중이다. 다른 오류 응답({"error": ...})과 같은 모양으로 준다 */
    @ExceptionHandler(IngestAlreadyRunningException.class)
    @ResponseStatus(HttpStatus.CONFLICT)
    Map<String, String> ingestAlreadyRunning() {
        return Map.of("error", "ingest already running");
    }

    private static AdminIngest.Run run(IngestLog entry) {
        return new AdminIngest.Run(entry.getId(), entry.getKind().name(), entry.getStatus().name(), entry.getStartedAt(),
                entry.getFinishedAt(), entry.getMessage(), entry.getRequestsUsed());
    }
}
