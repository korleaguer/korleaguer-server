package com.korleaguer.member;

import com.korleaguer.domain.Account;
import org.springframework.security.config.oauth2.client.CommonOAuth2Provider;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.ClientAuthenticationMethod;
import org.springframework.security.oauth2.core.oidc.IdTokenClaimNames;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 키가 설정된 공급자들의 로그인 설정(이슈 #514). 비어 있으면 로그인이 꺼진다.
 * <p>
 * 두 공급자 모두 OpenID Connect로 {@code openid} 범위만 요청한다. 그러면 공급자는 회원번호(sub)가 든 ID 토큰만 주고
 * 이름·이메일·사진은 주지 않는다. 우리도 회원번호만 저장한다(계정 표 account). 등록 이름(kakao, google)이 로그인 주소
 * ({@code /oauth2/authorization/kakao})와 돌아올 주소({@code /login/oauth2/code/kakao})에 들어간다.
 */
public record LoginClients(List<ClientRegistration> registrations) {

    static final String KAKAO = "kakao";
    static final String GOOGLE = "google";

    static LoginClients from(LoginProperties properties) {
        String redirectUri = properties.pageUrl("/login/oauth2/code/{registrationId}");
        if (redirectUri.startsWith("/")) {
            redirectUri = "{baseUrl}" + redirectUri;
        }
        List<ClientRegistration> registrations = new ArrayList<>();
        if (properties.kakao().enabled(KAKAO)) {
            registrations.add(kakao(properties.kakao(), redirectUri));
        }
        if (properties.google().enabled(GOOGLE)) {
            registrations.add(google(properties.google(), redirectUri));
        }
        return new LoginClients(List.copyOf(registrations));
    }

    /**
     * 카카오 로그인(OpenID Connect). 카카오 개발자 콘솔에서 카카오 로그인과 OpenID Connect를 켜야 ID 토큰이 온다.
     * 카카오는 기본 공급자 목록에 없어 주소를 직접 적는다(카카오 로그인 REST API 문서). 비밀 값은 몸통(POST)으로 보낸다.
     */
    static ClientRegistration kakao(LoginProperties.Client client, String redirectUri) {
        return ClientRegistration.withRegistrationId(KAKAO)
                .clientId(client.clientId())
                .clientSecret(client.clientSecret())
                .clientAuthenticationMethod(ClientAuthenticationMethod.CLIENT_SECRET_POST)
                .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
                .redirectUri(redirectUri)
                .scope("openid")
                .authorizationUri("https://kauth.kakao.com/oauth/authorize")
                .tokenUri("https://kauth.kakao.com/oauth/token")
                .jwkSetUri("https://kauth.kakao.com/.well-known/jwks.json")
                .issuerUri("https://kauth.kakao.com")
                .userNameAttributeName(IdTokenClaimNames.SUB)
                .clientName("Kakao")
                .build();
    }

    /**
     * 구글 로그인. 주소는 Spring Security가 아는 구글 설정을 쓰고, 범위만 openid로 줄인다(기본은 profile·email까지 받는다).
     * 사용자 정보 주소도 지운다. 있으면 Spring Security가 로그인마다 구글에 한 번 더 묻는데, 회원번호는 ID 토큰에 이미 있다.
     */
    static ClientRegistration google(LoginProperties.Client client, String redirectUri) {
        return CommonOAuth2Provider.GOOGLE.getBuilder(GOOGLE)
                .clientId(client.clientId())
                .clientSecret(client.clientSecret())
                .redirectUri(redirectUri)
                .scope("openid")
                .userInfoUri(null)
                .userNameAttributeName(IdTokenClaimNames.SUB)
                .build();
    }

    /** 등록 이름(kakao, google)의 공급자 */
    static Account.Provider provider(String registrationId) {
        return Account.Provider.valueOf(registrationId.toUpperCase(Locale.ROOT));
    }
}
