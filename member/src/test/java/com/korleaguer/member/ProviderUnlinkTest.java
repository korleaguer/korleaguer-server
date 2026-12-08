package com.korleaguer.member;

import com.korleaguer.domain.Account;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

/**
 * 탈퇴 때 카카오 앱 연결 끊기(이슈 #522). 키가 없거나 카카오에 닿지 않아도 탈퇴를 막지 않는다.
 * 실제 요청 모양과 탈퇴 전체 흐름은 app의 LoginFlowTest가 본다.
 */
class ProviderUnlinkTest {

    private HttpServer kakao;
    private final AtomicInteger requests = new AtomicInteger();

    @BeforeEach
    void startKakao() throws IOException {
        kakao = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        kakao.createContext("/", exchange -> {
            requests.incrementAndGet();
            exchange.sendResponseHeaders(200, -1);
            exchange.close();
        });
        kakao.start();
    }

    @AfterEach
    void stopKakao() {
        kakao.stop(0);
    }

    private String kakaoApi() {
        return "http://127.0.0.1:" + kakao.getAddress().getPort();
    }

    @Test
    @DisplayName("어드민 키가 없으면 카카오를 부르지 않는다")
    void noAdminKey() {
        // given
        ProviderUnlink unlink = new ProviderUnlink(" ", kakaoApi());

        // when
        unlink.unlink(1L, Account.Provider.KAKAO, "123");

        // then
        assertThat(requests).hasValue(0);
    }

    @Test
    @DisplayName("구글 계정은 부르지 않는다")
    void google() {
        // given
        ProviderUnlink unlink = new ProviderUnlink("admin-key", kakaoApi());

        // when
        unlink.unlink(1L, Account.Provider.GOOGLE, "123");

        // then
        assertThat(requests).hasValue(0);
    }

    @Test
    @DisplayName("카카오에 닿지 않아도 오류를 내지 않는다")
    void unreachable() {
        // given: 아무도 듣지 않는 포트
        ProviderUnlink unlink = new ProviderUnlink("admin-key", "http://127.0.0.1:1");

        // when // then
        assertThatCode(() -> unlink.unlink(1L, Account.Provider.KAKAO, "123")).doesNotThrowAnyException();
    }
}
