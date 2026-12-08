package com.korleaguer.member;

import org.jspecify.annotations.Nullable;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * 카카오·구글 로그인 설정(korleaguer.login.*, 이슈 #514). 키(client id)가 없는 공급자는 로그인이 꺼진다.
 * 둘 다 없으면 로그인 주소가 없고, 나머지 API는 지금처럼 돈다.
 *
 * @param baseUrl 사람들이 들어오는 주소(운영 https://pigeon.ddns.net). 공급자에게 알려 줄 돌아올 주소와 로그인 뒤 보낼 주소를
 *                여기서 만든다. API는 Caddy 뒤 안쪽 주소로 요청을 받아, 요청에서 주소를 만들면 안쪽 주소가 된다.
 *                비우면(로컬·테스트) 요청 주소를 쓴다
 * @param secureCookie 세션 쿠키를 https로만 보내나. 운영은 true, http로 도는 로컬 개발만 false
 * @param kakaoAdminKey 카카오 앱의 어드민 키. 탈퇴한 사람의 카카오 앱 연결을 끊는 데만 쓴다(이슈 #522). 비우면 연결을 끊지 않는다
 */
@ConfigurationProperties("korleaguer.login")
public record LoginProperties(@Nullable String baseUrl, @DefaultValue Client kakao, @DefaultValue Client google,
                              @DefaultValue("true") boolean secureCookie, @Nullable String kakaoAdminKey) {

    /** 공급자 콘솔에서 받은 앱 키와 비밀 값. 비밀 값은 서버 환경 변수로만 넣는다 */
    public record Client(@Nullable String clientId, @Nullable String clientSecret) {

        /** 키가 있어 이 공급자로 로그인할 수 있나. 키만 있고 비밀 값이 없으면 설정 실수라 앱이 뜨지 않게 막는다 */
        boolean enabled(String name) {
            if (clientId == null || clientId.isBlank()) {
                return false;
            }
            if (clientSecret == null || clientSecret.isBlank()) {
                throw new IllegalStateException("korleaguer.login." + name + ".client-secret is empty while client-id is set");
            }
            return true;
        }
    }

    /** 우리 사이트의 path(예 "/")를 사람들이 들어오는 주소로 */
    String pageUrl(String path) {
        if (baseUrl == null || baseUrl.isBlank()) {
            return path;
        }
        return baseUrl.replaceAll("/+$", "") + path;
    }
}
