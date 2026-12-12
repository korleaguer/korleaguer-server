package com.korleaguer.ingest;

import com.korleaguer.domain.HighlightTitle;
import com.korleaguer.domain.NewsArticle;
import com.korleaguer.domain.NewsBlockedHost;
import com.korleaguer.domain.NewsDestination;
import io.swagger.v3.oas.annotations.media.Schema;
import org.jspecify.annotations.Nullable;

import java.time.Instant;
import java.util.List;

/**
 * 관리자 콘텐츠 관리(/api/admin/content/**, 이슈 #530)가 주고받는 모양. DB 값을 그대로 옮기고, 화면에 보이는지는 웹이 이 값으로 그린다.
 */
public final class AdminContent {

    private AdminContent() {
    }

    /**
     * 기사 목록 한 쪽(늦게 받은 순)
     *
     * @param next       다음 쪽을 받을 때 before로 넘길 기사 번호. 더 없으면 null
     * @param subjects   기사가 있는 선수 모두(거르기 고르기용, 가나다순)
     * @param publishers 기사가 있는 언론사 모두(거르기 고르기용, 가나다순)
     */
    public record Articles(List<Article> articles, @Nullable Long next, List<String> subjects, List<String> publishers) {
    }

    /**
     * 기사 한 건과 그 기사에서 고른 거론 구단
     *
     * @param subject         그 기사가 다루는 선수(한글 이름)
     * @param titleKo         AI가 쓴 한국어 제목(영어 기사만). 없으면 null
     * @param summary         AI 요약. 없으면 null
     * @param summaryModel    요약한 모델과 지시문 판. 없으면 null
     * @param enrichedAt      마지막으로 요약을 시도한 시각. 없으면 null
     * @param enrichAttempts  지난 요약 뒤 페이지 읽기·요약에 실패한 횟수
     * @param summaryGivenUp  요약 없이 실패가 쌓여 수집이 더 해 보지 않는 기사인가(대시보드 '요약 실패'와 같은 뜻)
     * @param offTopic        AI가 '이 선수가 주인공이 아니다'라고 본 기사인가. 아직 보지 않았으면 null
     * @param moveKind        AI가 고른 이적 소식 종류(domain.NewsArticle.MoveKind 이름). 아니거나 아직이면 null
     * @param hiddenAt        관리자가 숨긴 시각. 숨기지 않았으면 null
     * @param activePublisher 지금 수집하는 언론사인가(아니면 숨기지 않아도 화면에 보이지 않는다)
     * @param destinations    이 기사에서 고른 거론 구단
     */
    public record Article(long id, String subject, String title, @Nullable String titleKo, String publisher, String url,
                          Instant publishedAt, Instant fetchedAt, @Nullable String summary, @Nullable String summaryModel,
                          @Nullable Instant enrichedAt, int enrichAttempts, boolean summaryGivenUp,
                          @Nullable Boolean offTopic,
                          @Schema(allowableValues = {"TRADE_RUMOR", "RELEASE_RUMOR", "FA_RUMOR", "SIGNED", "TEAM_ADDITION"})
                          @Nullable String moveKind,
                          @Nullable Instant hiddenAt, boolean activePublisher, List<Destination> destinations) {

        static Article of(NewsArticle a, List<NewsDestination> destinations, boolean activePublisher) {
            return new Article(a.getId(), a.getSubject(), a.getTitle(), a.getTitleKo(), a.getPublisher(), a.getUrl(),
                    a.getPublishedAt(), a.getFetchedAt(), a.getSummary(), a.getSummaryModel(), a.getEnrichedAt(),
                    a.getEnrichAttempts(),
                    a.getSummary() == null && a.getEnrichAttempts() >= NewsArticle.ENRICH_ATTEMPTS,
                    a.getOffTopic(), a.getMoveKind() == null ? null : a.getMoveKind().name(), a.getHiddenAt(),
                    activePublisher, destinations.stream().map(Destination::of).toList());
        }
    }

    /**
     * 기사에서 고른 거론 구단 한 줄
     *
     * @param team   MLB 대표 약어
     * @param stance LINKED(갈 수 있다는 거론) · DOUBTED(가지 않을 것이라는 전망)
     */
    public record Destination(long id, String team,
                              @Schema(allowableValues = {"LINKED", "DOUBTED"}) String stance) {

        static Destination of(NewsDestination d) {
            return new Destination(d.getId(), d.getTeam(), d.getStance().name());
        }
    }

    /**
     * AI 요약 한 건 다시 만들기의 결과
     *
     * @param outcome DONE(붙였다) · FAILED(기사 탓 실패, 시도로 센다) · WAIT(요약 서비스 문제) · SKIP(사이트가 막았거나 쉬는 중) ·
     *                OFF(해 보지 않았다)
     * @param reason  붙이지 못한 까닭(관리자에게 그대로 보인다). 붙였으면 null
     * @param article 결과를 반영한 기사
     */
    public record Resummary(@Schema(allowableValues = {"DONE", "FAILED", "WAIT", "SKIP", "OFF"}) String outcome,
                            @Nullable String reason, Article article) {
    }

    /** 기사 페이지를 읽지 않는 사이트 모두(사이트 이름순) */
    public record BlockedHosts(List<BlockedHost> hosts) {
    }

    /**
     * @param host         사이트(호스트 이름)
     * @param blockedUntil 이 시각까지 기사 페이지를 읽지 않는다
     * @param active       지금도 막혀 있나(시각이 지났으면 다음 차례부터 다시 읽는다)
     */
    public record BlockedHost(String host, Instant blockedUntil, boolean active) {

        static BlockedHost of(NewsBlockedHost h, Instant now) {
            return new BlockedHost(h.getHost(), h.getBlockedUntil(), now.isBefore(h.getBlockedUntil()));
        }
    }

    /**
     * 사이트 막기 요청
     *
     * @param host 사이트(호스트 이름, 예: www.example.com)
     * @param days 지금부터 며칠 동안 막을지(1~365)
     */
    public record BlockRequest(String host, int days) {
    }

    /**
     * 하이라이트 제목 번역 목록 한 쪽(늦게 옮긴 순)
     *
     * @param next 다음 쪽을 받을 때 before로 넘길 번호. 더 없으면 null
     */
    public record HighlightTitles(List<Title> titles, @Nullable Long next) {
    }

    /**
     * 하이라이트 제목 번역 한 줄
     *
     * @param promptVersion 옮긴 모델과 지시문 판. 관리자가 고쳤으면 admin
     * @param corrected     관리자가 고친 번역인가(수집이 다시 옮겨 덮어쓰지 않는다)
     * @param createdAt     옮긴(고친) 시각. 모르면 null
     */
    public record Title(long id, String titleEn, String titleKo, String promptVersion, boolean corrected,
                        @Nullable Instant createdAt) {

        static Title of(HighlightTitle t) {
            return new Title(t.getId(), t.getTitleEn(), t.getTitleKo(), t.getPromptVersion(), t.isCorrected(),
                    t.getCreatedAt());
        }
    }

    /**
     * 번역 고치기 요청
     *
     * @param titleKo 고친 한국어 제목(1~100자)
     */
    public record TitleRequest(String titleKo) {
    }
}
