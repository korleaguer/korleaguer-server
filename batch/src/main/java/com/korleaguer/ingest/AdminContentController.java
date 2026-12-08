package com.korleaguer.ingest;

import com.korleaguer.config.NewsProperties;
import com.korleaguer.config.ResponseCaches;
import com.korleaguer.domain.AdminAudit;
import com.korleaguer.domain.HighlightTitle;
import com.korleaguer.domain.HighlightTitleRepository;
import com.korleaguer.domain.NewsArticle;
import com.korleaguer.domain.NewsArticleRepository;
import com.korleaguer.domain.NewsBlockedHostRepository;
import com.korleaguer.domain.NewsDestination;
import com.korleaguer.domain.NewsDestinationRepository;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * 관리자 콘텐츠 관리(이슈 #530): 잘못 들어온 기사와 AI 결과(요약, 거론 구단, 하이라이트 제목 번역)를 고치거나 숨긴다.
 * 웹 서버가 관리자의 세션 쿠키를 넘겨 부른다. /api/admin/** 아래라 권한 검사(member.AdminOnly)와 작업 기록(member.AdminAuditFilter)이
 * 저절로 걸린다. 바꾸는 요청은 작업 기록에 사람이 읽을 설명(AdminAudit.DETAIL)을 붙인다.
 * <ul>
 *   <li>기사는 지우지 않고 숨긴다(되살릴 수 있다). 숨긴 기사는 화면 어디에도 보이지 않는다(NewsArticleRepository.SHOWN).</li>
 *   <li>요약 다시 만들기는 수집의 요약 코드(NewsEnricher)를 그대로 부르고, 붙이지 못하면 그 까닭을 그대로 돌려준다.</li>
 *   <li>바꾼 것은 저장을 DB에 바로 보내고(saveAndFlush) 그 데이터가 나오는 화면 캐시만 비운다(ResponseCaches.clearIfDataChanged:
 *       기사·거론 구단은 홈·선수 페이지, 번역은 영상 목록). 막은 사이트 목록은 화면에 나오지 않아 비우지 않는다.</li>
 *   <li>요청 안에서 트랜잭션을 길게 잡지 않는다. 요약 다시 만들기는 기사 페이지와 AI를 부르느라 몇 초 걸린다.</li>
 * </ul>
 * 이 화면의 목록은 관리자만 보고 늘 지금 값이 필요해 캐시하지 않는다.
 */
@RestController
@RequestMapping("/api/admin/content")
@ApiResponse(responseCode = "401", description = "로그인하지 않았다", content = @Content)
@ApiResponse(responseCode = "403", description = "관리자가 아니다", content = @Content)
class AdminContentController {

    /** 기사 목록 한 쪽의 기사 수 */
    static final int ARTICLES_PAGE = 30;
    /** 번역 목록 한 쪽의 줄 수 */
    static final int TITLES_PAGE = 50;
    static final int MAX_BLOCK_DAYS = 365;
    static final int MAX_TITLE_KO = 100;
    static final int MAX_QUERY = 50;
    /** 호스트 이름: 소문자·숫자·'-'로 된 이름을 '.'으로 이은 것(점이 하나 이상) */
    private static final Pattern HOST = Pattern.compile("^(?=.{4,253}$)([a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?\\.)+[a-z0-9-]{2,63}$");

    private final NewsArticleRepository articles;
    private final NewsDestinationRepository destinations;
    private final NewsBlockedHostRepository blockedHosts;
    private final HighlightTitleRepository titles;
    private final NewsEnricher enricher;
    private final NewsProperties newsProperties;
    private final ResponseCaches caches;
    private final Clock clock;

    AdminContentController(NewsArticleRepository articles, NewsDestinationRepository destinations,
                           NewsBlockedHostRepository blockedHosts, HighlightTitleRepository titles, NewsEnricher enricher,
                           NewsProperties newsProperties, ResponseCaches caches, Clock clock) {
        this.articles = articles;
        this.destinations = destinations;
        this.blockedHosts = blockedHosts;
        this.titles = titles;
        this.enricher = enricher;
        this.newsProperties = newsProperties;
        this.caches = caches;
        this.clock = clock;
    }

    /**
     * 기사 목록 한 쪽(늦게 받은 순). 화면에 보이는지와 관계없이 모두 보인다.
     *
     * @param subject 이 선수(한글 이름)의 기사만
     * @param publisher 이 언론사의 기사만
     * @param givenUp 요약을 포기한 기사만
     * @param hidden  관리자가 숨긴 기사만
     * @param before  앞 쪽의 next(이 번호보다 앞서 받은 기사부터)
     */
    @GetMapping("/articles")
    @ApiResponse(responseCode = "200")
    AdminContent.Articles articles(@RequestParam(required = false) String subject,
                                   @RequestParam(required = false) String publisher,
                                   @RequestParam(defaultValue = "false") boolean givenUp,
                                   @RequestParam(defaultValue = "false") boolean hidden,
                                   @RequestParam(required = false) Long before) {
        List<NewsArticle> page = articles.findForAdmin(before == null ? Long.MAX_VALUE : before, blankToNull(subject),
                blankToNull(publisher), givenUp, NewsArticle.ENRICH_ATTEMPTS, hidden, PageRequest.of(0, ARTICLES_PAGE + 1));
        boolean more = page.size() > ARTICLES_PAGE;
        List<NewsArticle> shown = more ? page.subList(0, ARTICLES_PAGE) : page;
        Map<Long, List<NewsDestination>> byArticle = shown.isEmpty() ? Map.of()
                : destinations.findByArticleIdIn(shown.stream().map(NewsArticle::getId).toList()).stream()
                        .sorted(Comparator.comparing(NewsDestination::getId))
                        .collect(Collectors.groupingBy(NewsDestination::getArticleId));
        Set<String> active = newsProperties.publishers();
        List<AdminContent.Article> items = shown.stream()
                .map(a -> AdminContent.Article.of(a, byArticle.getOrDefault(a.getId(), List.of()),
                        active.contains(a.getPublisher())))
                .toList();
        return new AdminContent.Articles(items, more ? shown.getLast().getId() : null, articles.findSubjects(),
                articles.findPublishers());
    }

    /** 기사를 숨긴다. 화면 어디에도 보이지 않고, 수집도 그 기사에 AI를 부르지 않는다. 되살릴 수 있다 */
    @PostMapping("/articles/{id}/hide")
    @ApiResponse(responseCode = "200")
    @ApiResponse(responseCode = "404", description = "그런 기사가 없다", content = @Content)
    AdminContent.Article hide(@PathVariable long id, HttpServletRequest request) {
        NewsArticle article = article(id);
        articles.hide(id, clock.instant()); // 숨긴 시각 칸만 바꾼다(수집이 같은 기사를 저장해도 덮어쓰지 않게, NewsArticle.hiddenAt)
        audit(request, "기사 " + id + " 숨김: " + article.getSubject() + " · " + article.getTitle());
        caches.clearIfDataChanged("관리자가 기사 " + id + " 숨김");
        return view(article(id));
    }

    /** 숨긴 기사를 되살린다 */
    @PostMapping("/articles/{id}/unhide")
    @ApiResponse(responseCode = "200")
    @ApiResponse(responseCode = "404", description = "그런 기사가 없다", content = @Content)
    AdminContent.Article unhide(@PathVariable long id, HttpServletRequest request) {
        NewsArticle article = article(id);
        articles.unhide(id); // 숨긴 시각 칸만 바꾼다(수집이 같은 기사를 저장해도 덮어쓰지 않게, NewsArticle.hiddenAt)
        audit(request, "기사 " + id + " 되살림: " + article.getSubject() + " · " + article.getTitle());
        caches.clearIfDataChanged("관리자가 기사 " + id + " 되살림");
        return view(article(id));
    }

    /**
     * AI 요약을 지금 다시 만든다(요약이 있어도 새로). 붙이지 못하면 까닭과 함께 그대로 알린다(응답은 200, outcome으로 가른다).
     * 다시 요약하면 거론 구단도 다음 수집 차례에 다시 고른다(NewsTagger: 고른 뒤 요약이 붙은 기사).
     */
    @PostMapping("/articles/{id}/resummarize")
    @ApiResponse(responseCode = "200")
    @ApiResponse(responseCode = "404", description = "그런 기사가 없다", content = @Content)
    AdminContent.Resummary resummarize(@PathVariable long id, HttpServletRequest request) {
        NewsArticle article = article(id);
        NewsEnricher.Tried tried = enricher.resummarize(article);
        audit(request, "기사 " + id + " 요약 다시 만들기: "
                + (tried.reason() == null ? "붙임" : tried.outcome() + " " + tried.reason()));
        caches.clearIfDataChanged("관리자가 기사 " + id + " 요약 다시 만듦");
        return new AdminContent.Resummary(tried.outcome().name(), tried.reason(), view(article(id)));
    }

    /**
     * 잘못 붙은 거론 구단 한 줄을 지운다. 그 기사의 요약이 바뀌거나 고르는 지시문 판이 바뀌면 수집이 다시 고르므로 다시 붙을 수 있다.
     * 응답은 그 줄이 있던 기사(남은 거론 구단 포함)다
     */
    @DeleteMapping("/destinations/{id}")
    @ApiResponse(responseCode = "200")
    @ApiResponse(responseCode = "404", description = "그런 거론 구단 줄이 없다", content = @Content)
    AdminContent.Article deleteDestination(@PathVariable long id, HttpServletRequest request) {
        NewsDestination destination = destinations.findById(id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "destination not found"));
        destinations.deleteById(id); // 트랜잭션 밖이라 지우기는 그 자리에서 DB에 나간다(캐시 비우기가 바로 본다)
        audit(request, "거론 구단 " + destination.getTeam() + " 지움(기사 " + destination.getArticleId() + ")");
        caches.clearIfDataChanged("관리자가 기사 " + destination.getArticleId() + "의 거론 구단 지움");
        return view(article(destination.getArticleId()));
    }

    /** 기사 페이지를 읽지 않는 사이트 모두. 기사 페이지를 막은(401·403·451) 사이트를 수집이 스스로 넣은 것도 함께다 */
    @GetMapping("/blocked-hosts")
    @ApiResponse(responseCode = "200")
    AdminContent.BlockedHosts blockedHosts() {
        Instant now = clock.instant();
        return new AdminContent.BlockedHosts(blockedHosts.findAll(Sort.by("host")).stream()
                .map(h -> AdminContent.BlockedHost.of(h, now))
                .toList());
    }

    /** 이 사이트의 기사 페이지를 days일 동안 읽지 않는다(피드는 계속 받는다). 이미 있으면 기간을 지금부터 다시 센다 */
    @PostMapping("/blocked-hosts")
    @ApiResponse(responseCode = "200")
    @ApiResponse(responseCode = "400", description = "사이트 이름이나 기간이 맞지 않다", content = @Content)
    AdminContent.BlockedHosts block(@RequestBody AdminContent.BlockRequest body, HttpServletRequest request) {
        String host = body.host() == null ? "" : body.host().trim().toLowerCase(Locale.ROOT);
        if (!HOST.matcher(host).matches()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "invalid host");
        }
        if (body.days() < 1 || body.days() > MAX_BLOCK_DAYS) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "days must be 1-" + MAX_BLOCK_DAYS);
        }
        enricher.blockHost(host, clock.instant().plus(Duration.ofDays(body.days())));
        audit(request, "사이트 " + host + " 기사 페이지 " + body.days() + "일 막음");
        return blockedHosts();
    }

    /** 막은 사이트에서 뺀다. 다음 수집 차례부터 그 사이트의 기사 페이지를 다시 읽는다 */
    @DeleteMapping("/blocked-hosts/{host}")
    @ApiResponse(responseCode = "200")
    @ApiResponse(responseCode = "404", description = "막은 사이트 목록에 없다", content = @Content)
    AdminContent.BlockedHosts unblock(@PathVariable String host, HttpServletRequest request) {
        if (!enricher.unblockHost(host)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "host not blocked");
        }
        audit(request, "사이트 " + host + " 막기 풀음");
        return blockedHosts();
    }

    /**
     * 하이라이트 제목 번역 목록 한 쪽(늦게 옮긴 순)
     *
     * @param q      영어 제목이나 한국어 번역에 이 글자가 있는 것만
     * @param before 앞 쪽의 next
     */
    @GetMapping("/highlight-titles")
    @ApiResponse(responseCode = "200")
    @ApiResponse(responseCode = "400", description = "검색어가 너무 길다", content = @Content)
    AdminContent.HighlightTitles highlightTitles(@RequestParam(required = false) String q,
                                                 @RequestParam(required = false) Long before) {
        String query = blankToNull(q);
        if (query != null && query.length() > MAX_QUERY) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "query too long");
        }
        List<HighlightTitle> page = titles.findForAdmin(before == null ? Long.MAX_VALUE : before,
                query == null ? null : likePattern(query), PageRequest.of(0, TITLES_PAGE + 1));
        boolean more = page.size() > TITLES_PAGE;
        List<HighlightTitle> shown = more ? page.subList(0, TITLES_PAGE) : page;
        return new AdminContent.HighlightTitles(shown.stream().map(AdminContent.Title::of).toList(),
                more ? shown.getLast().getId() : null);
    }

    /** 하이라이트 제목 번역을 고친다. 고친 번역은 수집이 다시 옮겨 덮어쓰지 않는다 */
    @PutMapping("/highlight-titles/{id}")
    @ApiResponse(responseCode = "200")
    @ApiResponse(responseCode = "400", description = "번역이 비었거나 100자를 넘는다", content = @Content)
    @ApiResponse(responseCode = "404", description = "그런 번역이 없다", content = @Content)
    AdminContent.Title correctTitle(@PathVariable long id, @RequestBody AdminContent.TitleRequest body,
                                    HttpServletRequest request) {
        String korean = body.titleKo() == null ? "" : body.titleKo().strip();
        if (korean.isEmpty() || korean.length() > MAX_TITLE_KO) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "titleKo must be 1-" + MAX_TITLE_KO + " chars");
        }
        HighlightTitle title = titles.findById(id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "title not found"));
        String before = title.getTitleKo();
        title.corrected(korean, clock.instant());
        titles.saveAndFlush(title);
        audit(request, "하이라이트 제목 번역 " + id + " 고침: " + before + " → " + korean);
        caches.clearIfDataChanged("관리자가 하이라이트 제목 번역 " + id + " 고침");
        return AdminContent.Title.of(title);
    }

    /** 이 컨트롤러가 던진 400·404를 다른 오류 응답({"error": ...})과 같은 모양으로 준다 */
    @ExceptionHandler(ResponseStatusException.class)
    ResponseEntity<Map<String, String>> failed(ResponseStatusException e) {
        return ResponseEntity.status(e.getStatusCode())
                .body(Map.of("error", e.getReason() == null ? "failed" : e.getReason()));
    }

    private NewsArticle article(long id) {
        return articles.findById(id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "news not found"));
    }

    private AdminContent.Article view(NewsArticle article) {
        return AdminContent.Article.of(article, destinations.findByArticleIdOrderByIdAsc(article.getId()),
                newsProperties.publishers().contains(article.getPublisher()));
    }

    private static void audit(HttpServletRequest request, String detail) {
        request.setAttribute(AdminAudit.DETAIL, detail);
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.strip();
    }

    /** 소문자로 바꾸고 LIKE의 '%'·'_'와 막는 글자 '!'를 '!'로 막은 뒤 앞뒤에 '%'를 붙인다 */
    static String likePattern(String query) {
        String escaped = query.toLowerCase(Locale.ROOT).replace("!", "!!").replace("%", "!%").replace("_", "!_");
        return "%" + escaped + "%";
    }
}
