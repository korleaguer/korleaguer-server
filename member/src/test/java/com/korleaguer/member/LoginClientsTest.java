package com.korleaguer.member;

import com.korleaguer.domain.Account;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.core.ClientAuthenticationMethod;

import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** 설정의 키로 어느 공급자 로그인을 켜는지, 공급자에게 무엇을 요청하는지 */
class LoginClientsTest {

    private static final LoginProperties.Client NONE = new LoginProperties.Client(null, null);

    private static LoginProperties properties(String baseUrl, LoginProperties.Client kakao, LoginProperties.Client google) {
        return new LoginProperties(baseUrl, kakao, google, true, null);
    }

    @Test
    @DisplayName("키가 하나도 없으면 로그인을 켜지 않는다")
    void noKeysMeansNoLogin() {
        // given
        LoginProperties properties = properties(null, NONE, new LoginProperties.Client(" ", null));

        // when
        LoginClients clients = LoginClients.from(properties);

        // then
        assertThat(clients.registrations()).isEmpty();
    }

    @Test
    @DisplayName("카카오 키만 있으면 카카오 로그인만 켜고, 회원번호만 받도록 openid 범위만 요청한다")
    void kakaoOnly() {
        // given
        LoginProperties properties = properties("https://pigeon.ddns.net",
                new LoginProperties.Client("kakao-key", "kakao-secret"), NONE);

        // when
        LoginClients clients = LoginClients.from(properties);

        // then
        assertThat(clients.registrations()).hasSize(1);
        ClientRegistration kakao = clients.registrations().getFirst();
        assertThat(kakao.getRegistrationId()).isEqualTo("kakao");
        assertThat(kakao.getScopes()).isEqualTo(Set.of("openid"));
        assertThat(kakao.getClientAuthenticationMethod()).isEqualTo(ClientAuthenticationMethod.CLIENT_SECRET_POST);
        assertThat(kakao.getProviderDetails().getIssuerUri()).isEqualTo("https://kauth.kakao.com");
        assertThat(kakao.getRedirectUri()).isEqualTo("https://pigeon.ddns.net/login/oauth2/code/{registrationId}");
        assertThat(kakao.getProviderDetails().getUserInfoEndpoint().getUri()).isNull();
    }

    @Test
    @DisplayName("구글은 기본으로 받던 이름·이메일을 빼고 openid 범위만 요청하고, 로그인 뒤 사용자 정보를 다시 묻지 않는다")
    void googleAsksOnlyOpenId() {
        // given
        LoginProperties properties = properties(null, NONE, new LoginProperties.Client("google-key", "google-secret"));

        // when
        ClientRegistration google = LoginClients.from(properties).registrations().getFirst();

        // then
        assertThat(google.getRegistrationId()).isEqualTo("google");
        assertThat(google.getScopes()).isEqualTo(Set.of("openid"));
        assertThat(google.getProviderDetails().getUserInfoEndpoint().getUri()).isNull();
    }

    @Test
    @DisplayName("들어오는 주소를 비우면 돌아올 주소를 요청 주소로 만들고, 끝의 / 는 겹치지 않게 뗀다")
    void redirectUriFromBaseUrl() {
        // given
        LoginProperties.Client kakao = new LoginProperties.Client("kakao-key", "kakao-secret");

        // when
        String blank = LoginClients.from(properties("", kakao, NONE)).registrations().getFirst().getRedirectUri();
        String slash = LoginClients.from(properties("https://pigeon.ddns.net/", kakao, NONE))
                .registrations().getFirst().getRedirectUri();

        // then
        assertThat(blank).isEqualTo("{baseUrl}/login/oauth2/code/{registrationId}");
        assertThat(slash).isEqualTo("https://pigeon.ddns.net/login/oauth2/code/{registrationId}");
    }

    @Test
    @DisplayName("키만 있고 비밀 값이 비었으면 설정 실수라 앱이 뜨지 않는다")
    void keyWithoutSecretFails() {
        // given
        LoginProperties properties = properties(null, new LoginProperties.Client("kakao-key", ""), NONE);

        // when // then
        assertThatThrownBy(() -> LoginClients.from(properties))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("korleaguer.login.kakao.client-secret");
    }

    @Test
    @DisplayName("등록 이름 kakao·google을 계정의 공급자로 바꾼다")
    void providerFromRegistrationId() {
        // when // then
        assertThat(LoginClients.provider("kakao")).isEqualTo(Account.Provider.KAKAO);
        assertThat(LoginClients.provider("google")).isEqualTo(Account.Provider.GOOGLE);
    }
}
