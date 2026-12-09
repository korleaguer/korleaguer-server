package com.korleaguer.member;

import com.korleaguer.domain.Account;
import com.korleaguer.domain.AccountRepository;
import org.springframework.security.authorization.AuthorizationDecision;
import org.springframework.security.authorization.AuthorizationManager;
import org.springframework.security.authorization.AuthorizationResult;
import org.springframework.security.core.Authentication;
import org.springframework.security.web.access.intercept.RequestAuthorizationContext;
import org.springframework.stereotype.Component;

import java.util.function.Supplier;

/**
 * 관리자 주소(/api/admin/**)를 여는 조건(이슈 #526): 로그인한 계정이 DB에서 관리자(Account.Role.ADMIN)인가.
 * 역할은 세션에 넣지 않고 요청마다 계정 표에서 읽는다. 그래서 역할을 빼거나 계정을 지우면 다음 요청부터 바로 막힌다.
 * 로그인하지 않은 요청은 Spring Security가 401로, 로그인했지만 관리자가 아닌 요청(계정이 없어진 세션 포함)은 403으로 답한다.
 * 관리자로 통과한 요청의 세션은 유지 기간을 관리자 기간(14일)으로 줄인다({@link AccountSession#shortenForAdmin}).
 */
@Component
class AdminOnly implements AuthorizationManager<RequestAuthorizationContext> {

    private final AccountRepository accounts;

    AdminOnly(AccountRepository accounts) {
        this.accounts = accounts;
    }

    @Override
    public AuthorizationResult authorize(Supplier<? extends Authentication> authentication,
                                         RequestAuthorizationContext context) {
        Authentication current = authentication.get();
        boolean admin = current != null && current.isAuthenticated() && current.getPrincipal() instanceof Long accountId
                && accounts.findById(accountId).map(Account::isAdmin).orElse(false);
        if (admin) {
            // 관리자 기능을 쓰는 세션은 쓰지 않으면 14일 뒤에 끝난다(이슈 #551)
            AccountSession.shortenForAdmin(context.getRequest());
        }
        return new AuthorizationDecision(admin);
    }
}
