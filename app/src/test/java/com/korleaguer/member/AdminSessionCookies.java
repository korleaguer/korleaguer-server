package com.korleaguer.member;

import jakarta.servlet.http.Cookie;
import org.springframework.session.FindByIndexNameSessionRepository;
import org.springframework.session.Session;
import org.springframework.session.SessionRepository;

import java.nio.charset.StandardCharsets;
import java.util.Base64;

/**
 * 다른 패키지의 관리자 API 테스트(수집 등)가 로그인한 세션 쿠키를 만드는 도우미. 공급자 흐름 대신 로그인이 끝난 뒤와 같은
 * 세션(계정 번호 하나, AccountSession.logIn이 적는 값)을 직접 저장한다. 세션 속성 이름이 member 패키지 안에만 보여 여기에 둔다
 */
public final class AdminSessionCookies {

    private AdminSessionCookies() {
    }

    /** 이 계정으로 로그인한 세션을 저장하고 그 쿠키(kl_session)를 준다 */
    public static Cookie signedIn(SessionRepository<? extends Session> sessions, long accountId) {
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
