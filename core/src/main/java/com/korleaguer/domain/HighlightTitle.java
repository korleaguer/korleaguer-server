package com.korleaguer.domain;

import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;

import java.time.Instant;

/**
 * 하이라이트 영상 영어 제목 하나의 한국어 번역(이슈 #199). 같은 영어 제목은 한 줄이고,
 * promptVersion은 옮긴 모델과 지시문 판이다(지금 판과 다르면 다시 옮겨 덮어쓴다).
 * 관리자가 고친 번역(이슈 #530)은 판이 {@link #CORRECTED}이고, 수집이 다시 옮겨 덮어쓰지 않는다.
 */
@Entity
public class HighlightTitle {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    /** 관리자가 고친 번역의 판. 수집(ingest.HighlightTitleIngest)은 이 판의 번역을 다시 옮기지 않는다 */
    public static final String CORRECTED = "admin";

    private String titleEn;
    private String titleKo;
    private String promptVersion;
    private Instant createdAt;

    protected HighlightTitle() {
    }

    public HighlightTitle(String titleEn) {
        this.titleEn = titleEn;
    }

    public void translated(String titleKo, String promptVersion, Instant createdAt) {
        this.titleKo = titleKo;
        this.promptVersion = promptVersion;
        this.createdAt = createdAt;
    }

    /** 관리자가 번역을 고쳤다(이슈 #530). 그 뒤로는 번역 규칙 판이 바뀌어도 수집이 덮어쓰지 않는다 */
    public void corrected(String titleKo, Instant at) {
        translated(titleKo, CORRECTED, at);
    }

    /** 관리자가 고친 번역인가 */
    public boolean isCorrected() {
        return CORRECTED.equals(promptVersion);
    }

    public Long getId() {
        return id;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public String getTitleEn() {
        return titleEn;
    }

    public String getTitleKo() {
        return titleKo;
    }

    public String getPromptVersion() {
        return promptVersion;
    }
}
