package com.korleaguer.member;

import com.korleaguer.domain.Account;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import java.time.Duration;

/**
 * 탈퇴한 사람과 공급자 앱의 연결을 끊는다(이슈 #522).
 * <ul>
 *   <li>카카오: 카카오 정책이 서비스 탈퇴 때 연결 끊기를 꼭 부르게 한다. 우리는 공급자 토큰을 저장하지 않으므로
 *       어드민 키와 회원번호(OpenID Connect의 sub가 카카오 회원번호다)로 부른다.</li>
 *   <li>구글: 토큰을 저장하지 않아 철회를 부를 수 없다. {@code openid} 범위만 받았으므로 계정을 지우는 것으로 끝낸다.
 *       남은 연결은 사람이 구글 계정 설정에서 지울 수 있다.</li>
 * </ul>
 * 연결 끊기가 실패해도(키 없음, 카카오 장애) 우리 쪽 탈퇴는 이미 끝났으므로 오류를 내지 않고 경고 로그만 남긴다.
 * 로그에는 회원번호 대신 우리 계정 번호를 적는다.
 */
@Component
class ProviderUnlink {

    static final String KAKAO_API = "https://kapi.kakao.com";
    private static final Logger log = LoggerFactory.getLogger(ProviderUnlink.class);

    private final @Nullable String kakaoAdminKey;
    private final RestClient kakao;

    @Autowired
    ProviderUnlink(LoginProperties properties) {
        this(properties.kakaoAdminKey(), KAKAO_API);
    }

    /** 카카오 주소를 바꿔 쓰는 생성자(테스트의 가짜 서버) */
    ProviderUnlink(@Nullable String kakaoAdminKey, String kakaoApi) {
        this.kakaoAdminKey = kakaoAdminKey;
        // 탈퇴 요청이 카카오를 기다리므로 짧게 끊는다
        SimpleClientHttpRequestFactory requestFactory = new SimpleClientHttpRequestFactory();
        requestFactory.setConnectTimeout(Duration.ofSeconds(3));
        requestFactory.setReadTimeout(Duration.ofSeconds(5));
        this.kakao = RestClient.builder().baseUrl(kakaoApi).requestFactory(requestFactory).build();
    }

    void unlink(long accountId, Account.Provider provider, String subject) {
        if (provider != Account.Provider.KAKAO) {
            return;
        }
        if (kakaoAdminKey == null || kakaoAdminKey.isBlank()) {
            log.warn("withdraw: kakao admin key is not set, kakao app link of account {} is left", accountId);
            return;
        }
        MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
        form.add("target_id_type", "user_id");
        form.add("target_id", subject);
        try {
            kakao.post()
                    .uri("/v1/user/unlink")
                    .header(HttpHeaders.AUTHORIZATION, "KakaoAK " + kakaoAdminKey)
                    .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                    .body(form)
                    .retrieve()
                    .toBodilessEntity();
        } catch (RestClientException e) {
            log.warn("withdraw: kakao unlink failed for account {}: {}", accountId, e.getMessage());
        }
    }
}
