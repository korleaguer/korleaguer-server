package com.korleaguer.member;

import com.korleaguer.domain.Account;
import com.korleaguer.domain.AccountRepository;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.DeferredSecurityContext;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.context.HttpRequestResponseHolder;
import org.springframework.security.web.context.SecurityContextRepository;
import org.springframework.session.FindByIndexNameSessionRepository;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.List;

/**
 * 로그인 상태를 세션에 두고 꺼낸다(이슈 #514). 세션에는 계정 번호(Long) 하나만 둔다.
 * <p>
 * Spring Security 기본은 로그인 정보 객체(SecurityContext) 전체를 세션에 직렬화해 넣는다. 그 클래스들의 직렬화 버전은
 * Spring Security 판이 바뀔 때 함께 바뀌어, 의존성을 올리면 DB에 남은 세션을 읽지 못해 모두 오류가 난다. 계정 번호만 두면
 * 판이 바뀌어도 그대로 읽힌다. 로그인하지 않은 요청에는 세션을 만들지 않는다.
 */
@Component
public class AccountSession implements SecurityContextRepository {

    /** 세션에 둔 계정 번호 */
    static final String ACCOUNT_ID = "korleaguer.accountId";

    /**
     * 로그인한 세션이 쓰지 않고 지나도 유지되는 기간. 쓸 때마다 다시 센다. 세션 쿠키 수명도 이 값이다
     * (MemberSecurityConfig.sessionCookie). 로그인하기 전 세션(공급자에 다녀오는 동안 잠깐 쓰는 것)은 짧은 기본값(spring.session.timeout)을 쓴다.
     */
    static final Duration LOGGED_IN = Duration.ofDays(90);

    /**
     * 관리자 계정의 세션이 쓰지 않고 지나도 유지되는 기간(이슈 #551). 관리자 세션은 회원 탈퇴·기사 숨기기·수집 실행을 할 수 있어,
     * 잃어버린 기기나 오래 안 쓴 브라우저에 남은 세션을 일반 계정보다 빨리 끝낸다. 쓸 때마다 다시 세는 것은 같다.
     * 쿠키 수명은 일반 계정과 같은 90일로 둔다(세션이 먼저 끝나면 쿠키는 로그인 안 한 것으로 읽힌다).
     */
    static final Duration ADMIN = Duration.ofDays(14);

    private final AccountRepository accounts;

    AccountSession(AccountRepository accounts) {
        this.accounts = accounts;
    }

    /** 로그인한 계정을 나타내는 로그인 정보. principal이 계정 번호다 */
    static Authentication authenticated(long accountId) {
        return UsernamePasswordAuthenticationToken.authenticated(accountId, null,
                List.of(new SimpleGrantedAuthority("ROLE_MEMBER")));
    }

    /**
     * 이 요청의 세션에 계정 로그인을 적고 쓰지 않아도 90일(관리자 계정은 14일) 남게 한다. 공급자 로그인이 끝났을 때
     * ({@link LoginSuccessHandler})와 앱 로그인 코드를 바꿀 때({@link AppLoginController}) 부른다.
     */
    void logIn(long accountId, HttpServletRequest request, HttpServletResponse response) {
        SecurityContext context = SecurityContextHolder.getContextHolderStrategy().createEmptyContext();
        context.setAuthentication(authenticated(accountId));
        SecurityContextHolder.getContextHolderStrategy().setContext(context);
        saveContext(context, request, response);
        boolean admin = accounts.findById(accountId).map(Account::isAdmin).orElse(false);
        request.getSession().setMaxInactiveInterval((int) (admin ? ADMIN : LOGGED_IN).toSeconds());
    }

    /**
     * 관리자 기능을 쓴 세션의 유지 기간이 관리자 기간보다 길면 그만큼으로 줄인다({@link AdminOnly}가 관리자 요청마다 부른다).
     * 로그인한 뒤에 관리자가 된 계정과, 이 규칙이 생기기 전에 90일로 로그인해 둔 관리자 세션이 여기서 줄어든다. 늘리지는 않는다.
     */
    static void shortenForAdmin(HttpServletRequest request) {
        HttpSession session = request.getSession(false);
        if (session != null && session.getMaxInactiveInterval() > ADMIN.toSeconds()) {
            session.setMaxInactiveInterval((int) ADMIN.toSeconds());
        }
    }

    @Override
    public DeferredSecurityContext loadDeferredContext(HttpServletRequest request) {
        return new DeferredSecurityContext() {
            @Override
            public SecurityContext get() {
                SecurityContext context = SecurityContextHolder.getContextHolderStrategy().createEmptyContext();
                Long accountId = accountId(request);
                if (accountId != null) {
                    context.setAuthentication(authenticated(accountId));
                }
                return context;
            }

            @Override
            public boolean isGenerated() {
                return accountId(request) == null;
            }
        };
    }

    /** 옛 방식의 읽기. Spring Security는 위 loadDeferredContext를 부르지만 인터페이스가 아직 이것을 꼭 구현하게 한다 */
    @Override
    @Deprecated
    public SecurityContext loadContext(HttpRequestResponseHolder requestResponseHolder) {
        return loadDeferredContext(requestResponseHolder.getRequest()).get();
    }

    /**
     * 계정 로그인 정보일 때만 세션에 적는다. 공급자 로그인이 막 끝난 순간의 로그인 정보(공급자 토큰 포함)는 적지 않고,
     * {@link LoginSuccessHandler}가 계정을 찾은 뒤 계정 번호로 다시 적는다. 로그아웃(빈 정보)은 세션을 지우는 쪽이 맡는다.
     */
    @Override
    public void saveContext(SecurityContext context, HttpServletRequest request, HttpServletResponse response) {
        Authentication authentication = context.getAuthentication();
        if (authentication == null || !authentication.isAuthenticated()
                || !(authentication.getPrincipal() instanceof Long accountId)) {
            return;
        }
        HttpSession session = request.getSession();
        session.setAttribute(ACCOUNT_ID, accountId);
        // 계정 번호로 그 계정의 세션을 모두 찾을 수 있게 적는다(계정을 지울 때 모든 기기를 로그아웃시킨다)
        session.setAttribute(FindByIndexNameSessionRepository.PRINCIPAL_NAME_INDEX_NAME, accountId.toString());
    }

    @Override
    public boolean containsContext(HttpServletRequest request) {
        return accountId(request) != null;
    }

    private static Long accountId(HttpServletRequest request) {
        HttpSession session = request.getSession(false);
        if (session == null) {
            return null;
        }
        return session.getAttribute(ACCOUNT_ID) instanceof Long id ? id : null;
    }
}
