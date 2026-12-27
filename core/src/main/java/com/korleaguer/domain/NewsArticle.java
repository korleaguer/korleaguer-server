package com.korleaguer.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;

import java.time.Instant;
import java.util.Objects;

/**
 * 관련 기사 한 건(제목·링크·언론사·발행 시각). 출처가 허락하면(news/sources.yml preview) 더 둔다:
 * leadText는 피드가 준 기사 첫머리, imageUrl·titleKo·summary는 기사 페이지의 대표 사진 주소와 Claude가 쓴
 * 한국어 제목·요약(NewsEnricher).
 * 본문·사진 파일은 저장하지 않는다(사진은 원본 주소만).
 * subject는 기사가 다루는 포스팅 선수의 한글 이름이다(포스팅 선수는 아직 명단에 없어 선수 번호가 없다).
 * 같은 선수에 같은 주소(urlHash)는 한 번만 둔다. 언론사가 내려 달라고 하면 그 줄을 지운다.
 * 관리자가 숨긴 기사(hiddenAt, 이슈 #530)는 화면 어디에도 보이지 않는다. 지우지 않고 숨겨서 되살릴 수 있다.
 */
@Entity
public class NewsArticle {

    /** 그 선수의 이적 소식 종류(AI가 MLB 선수 기사에서 고른다, 이슈 #504). 이적 소식이 아니면 null */
    public enum MoveKind {
        /** 지금 구단에서 트레이드될 수 있다는 이야기(가능성·전망·루머·관심 구단) */
        TRADE_RUMOR,
        /** 지금 구단에서 방출될 수 있다는 이야기(지명 할당·방출·논텐더 가능성, 이슈 #568). 화면 글자는 '방출설' */
        RELEASE_RUMOR,
        /** FA 선수가 어느 구단과 계약할지 거론되는 이야기 */
        FA_RUMOR,
        /** 계약이 실제로 맺어졌다(FA 계약·재계약·연장·트레이드 확정) */
        SIGNED,
        /** 그 선수의 구단이 같은 자리 선수를 데려왔거나 데려오려 한다 */
        TEAM_ADDITION
    }

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    private String subject;
    private String url;
    private String urlHash;
    private String title;
    private String publisher;
    private Instant publishedAt;
    private Instant fetchedAt;
    private String leadText;
    private String imageUrl;
    private String titleKo;
    private String summary;
    private String summaryModel;
    private Instant enrichedAt;
    private int enrichAttempts;
    private Instant pageReadAt;
    private Instant destinationsAt;
    private String destinationsModel;
    private int destinationAttempts;
    /** 그 선수가 주인공이 아닌 기사인가(AI 판단, 이슈 #129). 판단 전이면 null */
    private Boolean offTopic;
    /** 이적 소식 종류(이슈 #504). 이적 소식이 아니거나 아직 고르지 않았으면 null */
    @Enumerated(EnumType.STRING)
    private MoveKind moveKind;
    /** 이야기 이름(이슈 #618, 예: '키움 복귀설'). 묶이는 이야기가 없거나 아직 붙이지 않았으면 null */
    private String story;
    /** 이야기를 본 모델과 지시문 판. 아직 보지 않았으면 null */
    private String storyModel;
    private int storyAttempts;
    /** 관리자가 숨긴 시각(이슈 #530). 숨기지 않았으면 null */
    // 기사를 저장할 때는 쓰지 않는다(updatable = false). 수집은 기사를 읽어 두고 몇십 초 뒤에 저장하므로, 그 사이 관리자가
    // 숨기면 읽어 둔 빈 값으로 덮어쓴다. 숨기기·되살리기는 이 칸만 바꾸는 NewsArticleRepository.hide·unhide로 한다
    @Column(updatable = false)
    private Instant hiddenAt;

    protected NewsArticle() {
    }

    public NewsArticle(String subject, String url, String urlHash, String title, String publisher,
                       Instant publishedAt, Instant fetchedAt) {
        this.subject = subject;
        this.url = url;
        this.urlHash = urlHash;
        this.title = title;
        this.publisher = publisher;
        this.publishedAt = publishedAt;
        this.fetchedAt = fetchedAt;
    }

    public Long getId() {
        return id;
    }

    public String getSubject() {
        return subject;
    }

    public String getUrl() {
        return url;
    }

    public String getTitle() {
        return title;
    }

    public String getPublisher() {
        return publisher;
    }

    public Instant getPublishedAt() {
        return publishedAt;
    }

    public Instant getFetchedAt() {
        return fetchedAt;
    }

    public String getLeadText() {
        return leadText;
    }

    public String getImageUrl() {
        return imageUrl;
    }

    public String getTitleKo() {
        return titleKo;
    }

    public String getSummary() {
        return summary;
    }

    public String getSummaryModel() {
        return summaryModel;
    }

    public Instant getEnrichedAt() {
        return enrichedAt;
    }

    public int getEnrichAttempts() {
        return enrichAttempts;
    }

    public Instant getPageReadAt() {
        return pageReadAt;
    }

    /** 제목을 더 나은 표기로 바꾼다(피드가 부호를 뺀 제목을 줄 때, 기사 페이지의 제목으로) */
    public void retitle(String title) {
        if (title != null && !title.isBlank()) {
            this.title = title;
        }
    }

    /**
     * 기사 첫머리·대표 사진을 비어 있는 칸에만 채운다. 있던 값은 그대로 두고, null로 온 값은 넣지 않는다.
     * 피드에서 받을 때(NewsCollector)와 기사 페이지를 읽을 때(pageRead) 같은 규칙을 쓴다. 칸을 하나라도 채웠으면 true
     */
    public boolean fillIfEmpty(String leadText, String imageUrl) {
        boolean filled = false;
        if (this.leadText == null && leadText != null) {
            this.leadText = leadText;
            filled = true;
        }
        if (this.imageUrl == null && imageUrl != null) {
            this.imageUrl = imageUrl;
            filled = true;
        }
        return filled;
    }

    /** 기사 페이지를 읽었다. 피드가 주지 않은 앞부분·사진만 채운다(있던 값은 그대로) */
    public void pageRead(String leadText, String imageUrl, Instant at) {
        fillIfEmpty(leadText, imageUrl);
        this.pageReadAt = at;
    }

    /**
     * 요약을 붙였다(사진 주소·한국어 제목은 없을 수 있다). summaryModel은 요약한 모델과 지시문 판(예: claude-haiku-5-5/v3)이다.
     * 시도 횟수는 '요약하지 못한 횟수'라 0으로 돌린다. 그래야 지시문을 바꿀 때마다 이 기사를 다시 요약할 수 있다.
     */
    public void enriched(String imageUrl, String titleKo, String summary, String summaryModel, Instant at) {
        if (imageUrl != null) {
            this.imageUrl = imageUrl;
        }
        this.pageReadAt = at;
        this.titleKo = titleKo;
        this.summary = summary;
        this.summaryModel = summaryModel;
        this.enrichedAt = at;
        this.enrichAttempts = 0;
    }

    /**
     * 페이지 읽기·요약을 이만큼 실패하면 더 해 보지 않는다. 수집(ingest.NewsEnricher)이 다시 해 볼 기사를 고를 때와
     * 관리자 대시보드가 '요약을 포기한 기사'를 셀 때 같은 값을 쓴다
     */
    public static final int ENRICH_ATTEMPTS = 3;

    /** 이번에는 요약하지 못했다(ENRICH_ATTEMPTS번까지만 다시 해 본다). 옛 요약이 있으면 그대로 둔다 */
    public void enrichFailed(Instant at) {
        this.enrichedAt = at;
        this.enrichAttempts++;
    }

    public Instant getDestinationsAt() {
        return destinationsAt;
    }

    public String getDestinationsModel() {
        return destinationsModel;
    }

    public int getDestinationAttempts() {
        return destinationAttempts;
    }

    public Boolean getOffTopic() {
        return offTopic;
    }

    public MoveKind getMoveKind() {
        return moveKind;
    }

    /** 목록에서 뺄 기사인가(AI가 '주인공 아님'으로 판단). 판단 전이면 보인다 */
    public boolean isOffTopic() {
        return Boolean.TRUE.equals(offTopic);
    }

    /**
     * 행선지로 거론된 구단을 골랐다(구단 줄은 NewsDestination에 따로 둔다. 거론된 구단이 없어도 고른 것으로 적는다).
     * model은 고른 모델과 지시문 판이다. 판이 바뀌면 다시 고른다. offTopic은 같은 호출이 본 '주인공 아님'(모르면 null),
     * moveKind는 같은 호출이 고른 이적 소식 종류(아니거나 포스팅 선수 지시문이면 null)
     */
    public void destinationsTagged(String model, Instant at, Boolean offTopic, MoveKind moveKind) {
        this.offTopic = offTopic;
        this.moveKind = moveKind;
        this.destinationsModel = model;
        this.destinationsAt = at;
        this.destinationAttempts = 0;
    }

    /**
     * 이번에는 구단을 고르지 못했다(기사 탓, 몇 번까지만 다시 해 본다). 전에 고른 구단이 있으면 그대로 둔다.
     * 한 번도 고르지 못한 기사는 실패한 판(version)을 적어 두고, 판이 바뀌면 횟수를 처음부터 센다. 예전 판에서 다 실패한
     * 기사가 새 판으로는 한 번도 시도되지 않던 것을 막는다(이슈 #148)
     */
    public void destinationsFailed(String version) {
        if (destinationsAt == null && !Objects.equals(version, destinationsModel)) {
            this.destinationsModel = version;
            this.destinationAttempts = 0;
        }
        this.destinationAttempts++;
    }

    public String getStory() {
        return story;
    }

    public String getStoryModel() {
        return storyModel;
    }

    public int getStoryAttempts() {
        return storyAttempts;
    }

    /** 이야기를 봤다. story가 null이면 어느 이야기에도 묶이지 않은 것이다. model은 붙인 모델과 지시문 판이다 */
    public void storyNamed(String model, String story) {
        this.story = story;
        this.storyModel = model;
        this.storyAttempts = 0;
    }

    /** 답에서 이 기사 줄을 읽지 못했다(몇 번까지만 다시 해 본다). 판이 바뀌었으면 횟수를 처음부터 센다. 옛 판 이름은 새 이름을 받을 때까지 그대로 둔다 */
    public void storyFailed(String model) {
        if (!Objects.equals(model, storyModel)) {
            storyNamed(model, story);
        }
        this.storyAttempts++;
    }

    public Instant getHiddenAt() {
        return hiddenAt;
    }

    /** 관리자가 숨긴 기사인가(이슈 #530). 숨긴 기사는 화면 어디에도 보이지 않고 수집도 AI를 부르지 않는다 */
    public boolean isHidden() {
        return hiddenAt != null;
    }
}
