package com.korleaguer.domain;

import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;

import java.time.Instant;

/**
 * 관리자 작업 기록 한 줄(이슈 #526). /api/admin/**로 들어온 바꾸는 요청(GET·HEAD·OPTIONS가 아닌 것)을 member 모듈의
 * AdminAuditFilter가 응답을 낸 뒤 남긴다: 누가(계정 번호), 언제, 무엇을(메서드와 주소), 결과(응답 코드).
 * 컨트롤러는 어느 모듈에 있든 요청 속성 {@link #DETAIL}에 사람이 읽을 설명을 넣으면 함께 남는다
 * ({@code request.setAttribute(AdminAudit.DETAIL, "기사 123 숨김")}). 넣지 않아도 기록은 남는다.
 */
@Entity
public class AdminAudit {

    /** 컨트롤러가 사람이 읽을 설명을 넣는 요청 속성 이름. 값은 String이다 */
    public static final String DETAIL = "korleaguer.admin.auditDetail";

    static final int MAX_LENGTH = 500;

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    private long accountId;
    private Instant createdAt;
    private String method;
    private String path;
    private int status;
    private String detail;

    protected AdminAudit() {
    }

    /** path·detail은 500자에서 자른다 */
    public AdminAudit(long accountId, Instant createdAt, String method, String path, int status, String detail) {
        this.accountId = accountId;
        this.createdAt = createdAt;
        this.method = method;
        this.path = cut(path);
        this.status = status;
        this.detail = detail == null ? null : cut(detail);
    }

    private static String cut(String value) {
        return value.length() > MAX_LENGTH ? value.substring(0, MAX_LENGTH) : value;
    }

    public Long getId() {
        return id;
    }

    public long getAccountId() {
        return accountId;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public String getMethod() {
        return method;
    }

    public String getPath() {
        return path;
    }

    public int getStatus() {
        return status;
    }

    public String getDetail() {
        return detail;
    }
}
