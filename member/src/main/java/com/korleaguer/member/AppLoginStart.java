package com.korleaguer.member;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import org.jspecify.annotations.Nullable;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.client.web.DefaultOAuth2AuthorizationRequestResolver;
import org.springframework.security.oauth2.client.web.OAuth2AuthorizationRequestRedirectFilter;
import org.springframework.security.oauth2.client.web.OAuth2AuthorizationRequestResolver;
import org.springframework.security.oauth2.core.endpoint.OAuth2AuthorizationRequest;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.security.web.util.matcher.RequestMatcher;

import java.util.regex.Pattern;

/**
 * 로그인 시작 주소에 {@code ?app=1}이 붙었으면 앱이 시작한 로그인이라고 세션에 적는다(이슈 #524). 공급자에서 돌아오면
 * {@link LoginSuccessHandler}가 이 표시를 보고 홈 대신 앱 주소({@code korleaguer://auth?code=…})로 보낸다.
 * <p>
 * 앱은 PKCE(RFC 7636, 이슈 #531)의 {@code challenge}도 함께 보낸다: 앱만 아는 비밀 값(verifier)의 SHA-256을 base64url로 쓴 43자.
 * 표시로 이 값을 적어 두고, 코드는 이 값에 묶인다({@link AppLoginCodes}). 그래서 앱 주소를 가로챈 다른 앱은 코드를 써도 로그인하지
 * 못한다. 값이 없거나 모양이 틀리면 빈 값으로 적어, 로그인이 끝날 때 실패로 앱에 돌려보낸다.
 * 표시가 없는 로그인을 시작하면 지운다(같은 브라우저에서 앱 로그인을 하다 만 뒤 웹 로그인을 해도 웹 로그인으로 끝나게).
 * 공급자에게 보낼 요청은 Spring Security 기본 그대로 만든다.
 * <p>
 * 등록하지 않은 공급자 이름({@code /oauth2/authorization/nope}, 대문자 {@code KAKAO})이면 요청을 만들지 않는다(이슈 #539).
 * 기본 구현은 그때 예외를 던져 500이 되는데, 이 주소는 바깥에 열려 있어 누구나 서버 오류를 만들 수 있었다. 만들지 않으면 없는 주소(404)로 끝난다.
 */
class AppLoginStart implements OAuth2AuthorizationRequestResolver {

    /** 세션에 적는 앱 로그인 표시. 값은 앱이 보낸 challenge(모양이 틀렸으면 빈 글자) */
    static final String APP_LOGIN = "korleaguer.appLogin";

    /** PKCE S256 challenge 모양: SHA-256(32바이트)을 base64url로 쓴 43자 */
    private static final Pattern CHALLENGE = Pattern.compile("[A-Za-z0-9_-]{43}");

    private static final String PROVIDER = "provider";

    /** 로그인 시작 주소. 기본 구현이 공급자 이름을 꺼내는 것과 같은 모양이다 */
    private static final RequestMatcher START = PathPatternRequestMatcher.withDefaults().matcher(
            OAuth2AuthorizationRequestRedirectFilter.DEFAULT_AUTHORIZATION_REQUEST_BASE_URI + "/{" + PROVIDER + "}");

    private final ClientRegistrationRepository registrations;

    private final OAuth2AuthorizationRequestResolver resolver;

    AppLoginStart(ClientRegistrationRepository registrations) {
        this.registrations = registrations;
        this.resolver = new DefaultOAuth2AuthorizationRequestResolver(registrations,
                OAuth2AuthorizationRequestRedirectFilter.DEFAULT_AUTHORIZATION_REQUEST_BASE_URI);
    }

    @Override
    public @Nullable OAuth2AuthorizationRequest resolve(HttpServletRequest request) {
        String provider = START.matcher(request).getVariables().get(PROVIDER);
        return provider == null || unknown(provider) ? null : mark(request, resolver.resolve(request));
    }

    @Override
    public @Nullable OAuth2AuthorizationRequest resolve(HttpServletRequest request, String clientRegistrationId) {
        return unknown(clientRegistrationId) ? null : mark(request, resolver.resolve(request, clientRegistrationId));
    }

    private boolean unknown(String provider) {
        return registrations.findByRegistrationId(provider) == null;
    }

    private static @Nullable OAuth2AuthorizationRequest mark(HttpServletRequest request,
                                                            @Nullable OAuth2AuthorizationRequest authorization) {
        if (authorization == null) {
            return null;
        }
        if ("1".equals(request.getParameter("app"))) {
            String challenge = request.getParameter("challenge");
            request.getSession().setAttribute(APP_LOGIN,
                    challenge != null && CHALLENGE.matcher(challenge).matches() ? challenge : "");
        } else {
            HttpSession session = request.getSession(false);
            if (session != null) {
                session.removeAttribute(APP_LOGIN);
            }
        }
        return authorization;
    }

    /**
     * 이 요청이 앱이 시작한 로그인의 끝이면 앱이 보낸 challenge(모양이 틀렸으면 빈 글자), 아니면 null. 표시는 읽으면서 지운다
     */
    static @Nullable String takeAppLogin(HttpServletRequest request) {
        HttpSession session = request.getSession(false);
        if (session == null || !(session.getAttribute(APP_LOGIN) instanceof String challenge)) {
            return null;
        }
        session.removeAttribute(APP_LOGIN);
        return challenge;
    }
}
