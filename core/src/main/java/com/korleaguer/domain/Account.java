package com.korleaguer.domain;

import jakarta.persistence.CollectionTable;
import jakarta.persistence.Column;
import jakarta.persistence.ElementCollection;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.OrderColumn;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;

/**
 * 로그인 계정(이슈 #514). 카카오·구글이 주는 회원번호(OpenID Connect의 sub)로 사람을 알아본다.
 * 이름·이메일·사진은 받지 않는다. 같은 사람이라도 다른 공급자로 들어오면 다른 계정이다(합칠 근거를 받지 않는다).
 */
@Entity
public class Account {

    /** 내 선수는 20명까지. 웹 쿠키의 내 선수와 같은 한도다 */
    public static final int MAX_PLAYERS = 20;

    /** 로그인 공급자. 이 이름이 DB에 그대로 들어가므로 이름을 바꾸면 그 공급자의 계정을 모두 잃는다 */
    public enum Provider {
        KAKAO,
        GOOGLE
    }

    /**
     * 계정의 역할(이슈 #526). 서버가 요청마다 이 값을 DB에서 읽어 관리자 주소(/api/admin/**)를 막는다. 세션에는 넣지 않아서
     * 역할을 바꾸면 다음 요청부터 바로 적용된다. 이 이름이 DB에 그대로 들어간다
     */
    public enum Role {
        USER,
        ADMIN
    }

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Enumerated(EnumType.STRING)
    private Provider provider;
    private String providerSubject;
    private Instant createdAt;
    private Instant lastLoginAt;

    @Enumerated(EnumType.STRING)
    private Role role = Role.USER;

    /** 내 선수 id(이슈 #520). 화면 순서대로 */
    @ElementCollection
    @CollectionTable(name = "account_player", joinColumns = @JoinColumn(name = "account_id"))
    @OrderColumn(name = "position")
    @Column(name = "player_id")
    private List<Long> playerIds = new ArrayList<>();

    protected Account() {
    }

    /** 처음 로그인한 사람의 계정 */
    public Account(Provider provider, String providerSubject, Instant now) {
        this.provider = provider;
        this.providerSubject = providerSubject;
        this.createdAt = now;
        this.lastLoginAt = now;
    }

    /** 관리자로 정한다. 운영의 처음 관리자는 SQL로 정하고(deploy/README.md '관리자 지정'), 이 메서드는 로컬 개발용 관리자가 쓴다 */
    public void grantAdmin() {
        this.role = Role.ADMIN;
    }

    /** 관리자에서 일반 회원으로 되돌린다(이슈 #528). 자기 자신을 막는 것은 부르는 쪽(member.MemberAdministration)이 한다 */
    public void revokeAdmin() {
        this.role = Role.USER;
    }

    /** 관리자 주소에 들어올 수 있나 */
    public boolean isAdmin() {
        return role == Role.ADMIN;
    }

    /** 다시 로그인했다 */
    public void loggedIn(Instant now) {
        this.lastLoginAt = now;
    }

    /**
     * 내 선수를 이 목록으로 바꾼다. 겹치는 선수는 처음 것만 남긴다.
     *
     * @throws IllegalArgumentException 겹친 것을 뺀 뒤에도 {@link #MAX_PLAYERS}명을 넘을 때
     */
    public void replacePlayers(List<Long> ids) {
        List<Long> distinct = List.copyOf(new LinkedHashSet<>(ids));
        if (distinct.size() > MAX_PLAYERS) {
            throw new IllegalArgumentException("my players must be at most " + MAX_PLAYERS + ": " + distinct.size());
        }
        playerIds.clear();
        playerIds.addAll(distinct);
    }

    /** 내 선수 id, 화면 순서대로 */
    public List<Long> getPlayerIds() {
        return List.copyOf(playerIds);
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

    public Role getRole() {
        return role;
    }
}
