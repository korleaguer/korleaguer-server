package com.korleaguer.member;

import com.korleaguer.domain.Account;
import com.korleaguer.domain.AccountRepository;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.context.SecurityContextHolderStrategy;
import org.springframework.security.oauth2.client.authentication.OAuth2AuthenticationToken;
import org.springframework.security.web.authentication.AuthenticationSuccessHandler;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.time.Clock;
import java.time.Duration;

/**
 * 공급자 로그인이 끝난 뒤(이슈 #514): 회원번호로 계정을 찾거나 처음이면 만들고, 세션에 계정 번호를 적고, 홈으로 보낸다.
 * 세션 번호는 그 전에 Spring Security가 새로 바꿔 둔다(로그인 전 세션 번호를 아는 사람이 로그인 세션을 쓰지 못하게).
 */
@Component
class LoginSuccessHandler implements AuthenticationSuccessHandler {

    /**
     * 로그인한 세션이 쓰지 않고 지나도 유지되는 기간. 쓸 때마다 다시 센다. 세션 쿠키 수명도 이 값이다
     * (MemberSecurityConfig.sessionCookie). 로그인하기 전 세션(공급자에 다녀오는 동안 잠깐 쓰는 것)은 짧은 기본값(spring.session.timeout)을 쓴다.
     */
    static final Duration LOGGED_IN = Duration.ofDays(90);

    private final AccountRepository accounts;
    private final AccountSession accountSession;
    private final LoginProperties properties;
    private final Clock clock;
    private final SecurityContextHolderStrategy contexts = SecurityContextHolder.getContextHolderStrategy();

    LoginSuccessHandler(AccountRepository accounts, AccountSession accountSession, LoginProperties properties, Clock clock) {
        this.accounts = accounts;
        this.accountSession = accountSession;
        this.properties = properties;
        this.clock = clock;
    }

    @Override
    public void onAuthenticationSuccess(HttpServletRequest request, HttpServletResponse response,
                                        Authentication authentication) throws IOException {
        OAuth2AuthenticationToken token = (OAuth2AuthenticationToken) authentication;
        Account.Provider provider = LoginClients.provider(token.getAuthorizedClientRegistrationId());
        long accountId = login(provider, token.getName());

        SecurityContext context = contexts.createEmptyContext();
        context.setAuthentication(AccountSession.authenticated(accountId));
        contexts.setContext(context);
        accountSession.saveContext(context, request, response);
        request.getSession().setMaxInactiveInterval((int) LOGGED_IN.toSeconds());

        response.sendRedirect(properties.pageUrl("/"));
    }

    /** 계정을 찾거나 만들고 로그인 시각을 적는다. 같은 사람이 처음 로그인을 동시에 두 번 하면 한쪽은 이미 만든 계정을 다시 찾는다 */
    private long login(Account.Provider provider, String subject) {
        try {
            return loginOnce(provider, subject);
        } catch (DataIntegrityViolationException alreadyCreated) {
            return loginOnce(provider, subject);
        }
    }

    private long loginOnce(Account.Provider provider, String subject) {
        Account account = accounts.findByProviderAndProviderSubject(provider, subject)
                .orElseGet(() -> new Account(provider, subject, clock.instant()));
        account.loggedIn(clock.instant());
        return accounts.save(account).getId();
    }
}
