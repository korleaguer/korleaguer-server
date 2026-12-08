package com.korleaguer.domain;

import jakarta.persistence.Entity;
import jakarta.persistence.Id;

import java.time.Instant;

/**
 * 앱 로그인을 웹뷰로 넘기는 한 번 쓰는 코드(이슈 #524). 코드 자체는 두지 않고 해시만 둔다(DB를 읽어도 코드를 쓸 수 없다).
 * 만료와 한 번만 쓰기는 member 모듈의 AppLoginCodes가 맡는다.
 */
@Entity
public class AppLoginCode {

    @Id
    private String codeHash;
    private long accountId;
    private Instant expiresAt;

    protected AppLoginCode() {
    }

    public AppLoginCode(String codeHash, long accountId, Instant expiresAt) {
        this.codeHash = codeHash;
        this.accountId = accountId;
        this.expiresAt = expiresAt;
    }

    public long getAccountId() {
        return accountId;
    }

    /** now에 아직 쓸 수 있나 */
    public boolean usableAt(Instant now) {
        return now.isBefore(expiresAt);
    }
}
