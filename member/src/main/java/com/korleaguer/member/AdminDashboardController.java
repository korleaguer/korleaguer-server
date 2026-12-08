package com.korleaguer.member;

import com.korleaguer.domain.Account;
import com.korleaguer.domain.AccountRepository;
import com.korleaguer.domain.AdminAudit;
import com.korleaguer.domain.AdminAuditRepository;
import com.korleaguer.domain.IngestLog;
import com.korleaguer.domain.IngestLogRepository;
import com.korleaguer.domain.IngestStatus;
import com.korleaguer.domain.NewsArticle;
import com.korleaguer.domain.NewsArticleRepository;
import com.korleaguer.domain.PhotoRepository;
import com.korleaguer.photo.PhotoSources;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.info.BuildProperties;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 관리자 대시보드(이슈 #526). 웹 서버가 관리자의 세션 쿠키를 넘겨 부른다. 관리자가 아니면 403, 로그인하지 않았으면 401이다
 * (MemberSecurityConfig·AdminOnly가 답한다). 사람마다 다르지 않지만 관리자만 보는 값이라 캐시하지 않는다.
 * <p>
 * 다른 관리자 화면(기사·수집·회원)의 API도 /api/admin/** 아래에 둔다. 그러면 권한 검사와 작업 기록(AdminAuditFilter)이 저절로 걸린다.
 */
@RestController
class AdminDashboardController {

    static final Duration RECENT_JOIN = Duration.ofDays(7);
    static final Duration RECENT_NEWS = Duration.ofHours(24);
    static final Duration RECENT_FAILURE = Duration.ofDays(7);

    private final AccountRepository accounts;
    private final IngestLogRepository ingestLogs;
    private final NewsArticleRepository articles;
    private final PhotoRepository photos;
    private final PhotoSources photoSources;
    private final AdminAuditRepository audits;
    private final JdbcTemplate jdbc;
    private final ObjectProvider<BuildProperties> build;
    private final Clock clock;

    AdminDashboardController(AccountRepository accounts, IngestLogRepository ingestLogs, NewsArticleRepository articles,
                             PhotoRepository photos, PhotoSources photoSources, AdminAuditRepository audits,
                             JdbcTemplate jdbc, ObjectProvider<BuildProperties> build, Clock clock) {
        this.accounts = accounts;
        this.ingestLogs = ingestLogs;
        this.articles = articles;
        this.photos = photos;
        this.photoSources = photoSources;
        this.audits = audits;
        this.jdbc = jdbc;
        this.build = build;
        this.clock = clock;
    }

    @GetMapping("/api/admin/dashboard")
    @Transactional(readOnly = true)
    @ApiResponse(responseCode = "200")
    @ApiResponse(responseCode = "401", description = "로그인하지 않았다", content = @Content)
    @ApiResponse(responseCode = "403", description = "관리자가 아니다", content = @Content)
    AdminDashboard dashboard() {
        Instant now = clock.instant();
        return new AdminDashboard(members(now), ingest(now), news(now), photos(), commit(),
                audits.findTop5ByOrderByCreatedAtDescIdDesc().stream().map(AdminDashboardController::action).toList(),
                now);
    }

    private AdminDashboard.Members members(Instant now) {
        // 끝난 세션은 Spring Session이 주기적으로 지우지만 그 사이에 남은 줄이 있어 만료 시각으로도 거른다.
        // PRINCIPAL_NAME은 로그인한 세션에만 있다(AccountSession이 계정 번호를 적는다). 공급자에 다녀오는 동안의 세션은 빠진다
        Long sessions = jdbc.queryForObject(
                "select count(*) from SPRING_SESSION where PRINCIPAL_NAME is not null and EXPIRY_TIME > ?", Long.class,
                now.toEpochMilli());
        return new AdminDashboard.Members(accounts.count(), accounts.countByCreatedAtGreaterThanEqual(now.minus(RECENT_JOIN)),
                sessions == null ? 0 : sessions, accounts.countByProvider(Account.Provider.KAKAO),
                accounts.countByProvider(Account.Provider.GOOGLE));
    }

    private AdminDashboard.Ingest ingest(Instant now) {
        return new AdminDashboard.Ingest(
                ingestLogs.findFirstByOrderByStartedAtDescIdDesc().map(AdminDashboardController::run).orElse(null),
                ingestLogs.findFirstByStatusOrderByStartedAtDescIdDesc(IngestStatus.SUCCESS)
                        .map(IngestLog::getFinishedAt).orElse(null),
                ingestLogs.findTop5ByStatusInAndStartedAtGreaterThanEqualOrderByStartedAtDescIdDesc(
                                List.of(IngestStatus.FAILED, IngestStatus.BLOCKED), now.minus(RECENT_FAILURE))
                        .stream().map(AdminDashboardController::run).toList());
    }

    private AdminDashboard.News news(Instant now) {
        Instant since = now.minus(RECENT_NEWS);
        return new AdminDashboard.News(articles.countByFetchedAtGreaterThanEqual(since), articles.countSummaryGivenUpSince(since, NewsArticle.ENRICH_ATTEMPTS));
    }

    /** 사진 본문은 읽지 않고 이름만 견준다 */
    private AdminDashboard.Photos photos() {
        Set<String> stored = new HashSet<>(photos.findAllKeys());
        List<String> expected = photoSources.all().entrySet().stream()
                .filter(e -> !PhotoSources.bundled(e.getValue()))
                .map(Map.Entry::getKey)
                .toList();
        int missing = (int) expected.stream().filter(key -> !stored.contains(key)).count();
        return new AdminDashboard.Photos(expected.size(), missing);
    }

    private @Nullable String commit() {
        BuildProperties properties = build.getIfAvailable();
        return properties == null ? null : properties.get("commit");
    }

    private static AdminDashboard.IngestRun run(IngestLog log) {
        return new AdminDashboard.IngestRun(log.getKind().name(), log.getStatus().name(), log.getStartedAt(),
                log.getFinishedAt(), log.getMessage());
    }

    private static AdminDashboard.AdminAction action(AdminAudit audit) {
        return new AdminDashboard.AdminAction(audit.getAccountId(), audit.getCreatedAt(), audit.getMethod(), audit.getPath(),
                audit.getStatus(), audit.getDetail());
    }
}
