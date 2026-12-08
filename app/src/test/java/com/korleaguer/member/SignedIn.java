package com.korleaguer.member;

import com.korleaguer.domain.Account;
import com.korleaguer.domain.AccountRepository;
import jakarta.servlet.http.Cookie;
import org.springframework.session.FindByIndexNameSessionRepository;
import org.springframework.session.Session;
import org.springframework.session.SessionRepository;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;

/**
 * 다른 패키지의 관리자 API 테스트가 쓰는 로그인 쿠키(이슈 #530). 계정을 만들고, 로그인이 끝난 뒤와 같은 세션(AccountSession.logIn이
 * 적는 계정 번호와 색인)을 DB에 저장해 그 쿠키를 준다. 공급자 흐름은 지나지 않는다.
 */
public final class SignedIn {

    private SignedIn() {
    }

    /** 관리자 계정(카카오, 회원번호 subject)으로 로그인한 쿠키 */
    public static Cookie admin(AccountRepository accounts, SessionRepository<? extends Session> sessions, String subject) {
        Account account = new Account(Account.Provider.KAKAO, subject, Instant.now());
        account.grantAdmin();
        return cookie(sessions, accounts.save(account).getId());
    }

    /** 관리자가 아닌 계정(카카오, 회원번호 subject)으로 로그인한 쿠키 */
    public static Cookie member(AccountRepository accounts, SessionRepository<? extends Session> sessions, String subject) {
        return cookie(sessions, accounts.save(new Account(Account.Provider.KAKAO, subject, Instant.now())).getId());
    }

    private static Cookie cookie(SessionRepository<? extends Session> sessions, long accountId) {
        String sessionId = save(sessions, accountId);
        return new Cookie("kl_session", Base64.getEncoder().encodeToString(sessionId.getBytes(StandardCharsets.UTF_8)));
    }

    private static <S extends Session> String save(SessionRepository<S> repository, long accountId) {
        S session = repository.createSession();
        session.setAttribute(AccountSession.ACCOUNT_ID, accountId);
        session.setAttribute(FindByIndexNameSessionRepository.PRINCIPAL_NAME_INDEX_NAME, Long.toString(accountId));
        session.setMaxInactiveInterval(AccountSession.LOGGED_IN);
        repository.save(session);
        return session.getId();
    }
}
