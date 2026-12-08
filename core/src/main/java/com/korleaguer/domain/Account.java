package com.korleaguer.domain;

import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;

import java.time.Instant;

/**
 * 로그인 계정(이슈 #514). 카카오·구글이 주는 회원번호(OpenID Connect의 sub)로 사람을 알아본다.
 * 이름·이메일·사진은 받지 않는다. 같은 사람이라도 다른 공급자로 들어오면 다른 계정이다(합칠 근거를 받지 않는다).
 */
@Entity
public class Account {

    /** 로그인 공급자. 이 이름이 DB에 그대로 들어가므로 이름을 바꾸면 그 공급자의 계정을 모두 잃는다 */
    public enum Provider {
        KAKAO,
        GOOGLE
    }

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Enumerated(EnumType.STRING)
    private Provider provider;
    private String providerSubject;
    private Instant createdAt;
    private Instant lastLoginAt;

    protected Account() {
    }

    /** 처음 로그인한 사람의 계정 */
    public Account(Provider provider, String providerSubject, Instant now) {
        this.provider = provider;
        this.providerSubject = providerSubject;
        this.createdAt = now;
        this.lastLoginAt = now;
    }

    /** 다시 로그인했다 */
    public void loggedIn(Instant now) {
        this.lastLoginAt = now;
    }

    public Long getId() {
        return id;
    }

    public Provider getProvider() {
        return provider;
    }

    public String getProviderSubject() {
        return providerSubject;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getLastLoginAt() {
        return lastLoginAt;
    }
}
