package com.korleaguer.member;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import org.jspecify.annotations.Nullable;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.client.web.DefaultOAuth2AuthorizationRequestResolver;
import org.springframework.security.oauth2.client.web.OAuth2AuthorizationRequestRedirectFilter;
import org.springframework.security.oauth2.client.web.OAuth2AuthorizationRequestResolver;
import org.springframework.security.oauth2.core.endpoint.OAuth2AuthorizationRequest;

/**
 * 로그인 시작 주소에 {@code ?app=1}이 붙었으면 앱이 시작한 로그인이라고 세션에 적는다(이슈 #524). 공급자에서 돌아오면
 * {@link LoginSuccessHandler}가 이 표시를 보고 홈 대신 앱 주소({@code korleaguer://auth?code=…})로 보낸다.
 * 표시가 없는 로그인을 시작하면 지운다(같은 브라우저에서 앱 로그인을 하다 만 뒤 웹 로그인을 해도 웹 로그인으로 끝나게).
 * 공급자에게 보낼 요청은 Spring Security 기본 그대로 만든다.
 */
class AppLoginStart implements OAuth2AuthorizationRequestResolver {

    /** 세션에 적는 앱 로그인 표시 */
    static final String APP_LOGIN = "korleaguer.appLogin";

    private final OAuth2AuthorizationRequestResolver resolver;

    AppLoginStart(ClientRegistrationRepository registrations) {
        this.resolver = new DefaultOAuth2AuthorizationRequestResolver(registrations,
                OAuth2AuthorizationRequestRedirectFilter.DEFAULT_AUTHORIZATION_REQUEST_BASE_URI);
    }

    @Override
    public @Nullable OAuth2AuthorizationRequest resolve(HttpServletRequest request) {
        return mark(request, resolver.resolve(request));
    }

    @Override
    public @Nullable OAuth2AuthorizationRequest resolve(HttpServletRequest request, String clientRegistrationId) {
        return mark(request, resolver.resolve(request, clientRegistrationId));
    }

    private static @Nullable OAuth2AuthorizationRequest mark(HttpServletRequest request,
                                                            @Nullable OAuth2AuthorizationRequest authorization) {
        if (authorization == null) {
            return null;
        }
        if ("1".equals(request.getParameter("app"))) {
            request.getSession().setAttribute(APP_LOGIN, Boolean.TRUE);
        } else {
            HttpSession session = request.getSession(false);
            if (session != null) {
                session.removeAttribute(APP_LOGIN);
            }
        }
        return authorization;
    }

    /** 이 요청이 앱이 시작한 로그인의 끝인가. 표시는 읽으면서 지운다 */
    static boolean takeAppLogin(HttpServletRequest request) {
        HttpSession session = request.getSession(false);
        if (session == null || session.getAttribute(APP_LOGIN) == null) {
            return false;
        }
        session.removeAttribute(APP_LOGIN);
        return true;
    }
}
