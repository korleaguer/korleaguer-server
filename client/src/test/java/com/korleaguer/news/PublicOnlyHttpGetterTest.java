package com.korleaguer.news;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** 바깥 사이트만 받는다: 서버 안쪽 주소로 가는 요청은 보내지 않는다(이슈 #550). 실제 요청은 가짜가 대신 받는다 */
class PublicOnlyHttpGetterTest {

    private static final HttpGetter.Reply OK = new HttpGetter.Reply(200, Map.of(), "ok".getBytes(StandardCharsets.UTF_8));

    private final List<URI> sent = new ArrayList<>();
    private final HttpGetter inner = (uri, headers) -> {
        sent.add(uri);
        return OK;
    };

    @ParameterizedTest(name = "{0}")
    @DisplayName("서버 안쪽을 가리키는 주소로는 요청을 보내지 않는다")
    @ValueSource(strings = {
            // 이 컴퓨터 자신
            "http://127.0.0.1:8080/api/admin/dashboard", "http://localhost:8080/", "http://[::1]/", "http://0.0.0.0/",
            // 사설 대역(도커 망, 공유기 안)
            "http://10.0.0.5/", "http://172.22.0.6:8080/api/home", "http://192.168.0.30/",
            // 사설 대역의 처음과 끝
            "http://172.16.0.0/", "http://172.31.255.255/",
            // 링크 로컬(클라우드 메타데이터 주소)
            "http://169.254.169.254/latest/meta-data/", "http://[fe80::1]/",
            // 통신사 공유 대역의 처음과 끝
            "http://100.64.0.0/", "http://100.127.255.255/",
            // 시험용 대역의 처음과 끝, 멀티캐스트, 예약 대역
            "http://198.18.0.0/", "http://198.19.255.255/", "http://224.0.0.1/", "http://240.0.0.0/",
            "http://255.255.255.255/",
            // 사설 IPv6, IPv4를 담은 IPv6
            "http://[fc00::1]/", "http://[fd12:3456::1]/", "http://[::ffff:10.0.0.1]/", "http://[::10.0.0.1]/",
    })
    void anAddressInsideTheServerIsNeverRequested(String url) {
        // given
        HttpGetter getter = new PublicOnlyHttpGetter(inner);

        // when // then
        assertThatThrownBy(() -> getter.get(URI.create(url), Map.of()))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("not a public address");
        assertThat(sent).isEmpty();
    }

    @ParameterizedTest(name = "{0}")
    @DisplayName("막는 대역 바로 바깥의 주소로는 요청을 보낸다")
    @ValueSource(strings = {
            "http://172.15.255.255/", "http://172.32.0.0/", "http://100.63.255.255/", "http://100.128.0.0/",
            "http://198.17.255.255/", "http://198.20.0.0/", "http://223.255.255.255/", "http://9.255.255.255/",
            "http://11.0.0.0/", "http://192.167.255.255/", "http://192.169.0.0/", "http://169.253.255.255/",
            "http://169.255.0.0/", "http://1.0.0.0/", "http://[2001:4860:4860::8888]/",
    })
    void anAddressJustOutsideABlockedRangeIsRequested(String url) throws IOException {
        // given
        HttpGetter getter = new PublicOnlyHttpGetter(inner);

        // when
        HttpGetter.Reply reply = getter.get(URI.create(url), Map.of());

        // then
        assertThat(reply).isSameAs(OK);
        assertThat(sent).containsExactly(URI.create(url));
    }

    @Test
    @DisplayName("이름이 안쪽 주소로 풀리면 요청을 보내지 않는다")
    void aNameThatResolvesToAnInsideAddressIsNeverRequested() {
        // given
        HttpGetter getter = new PublicOnlyHttpGetter(inner, host -> addresses("192.168.0.30"));

        // when // then
        assertThatThrownBy(() -> getter.get(URI.create("https://news.example.kr/view/1"), Map.of()))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("not a public address: news.example.kr");
        assertThat(sent).isEmpty();
    }

    @Test
    @DisplayName("이름이 바깥 주소와 안쪽 주소로 함께 풀려도 요청을 보내지 않는다")
    void aNameThatResolvesToBothOutsideAndInsideAddressesIsNeverRequested() {
        // given
        HttpGetter getter = new PublicOnlyHttpGetter(inner, host -> addresses("203.0.113.10", "127.0.0.1"));

        // when // then
        assertThatThrownBy(() -> getter.get(URI.create("https://news.example.kr/view/1"), Map.of()))
                .isInstanceOf(IOException.class);
        assertThat(sent).isEmpty();
    }

    @Test
    @DisplayName("이름이 바깥 주소로 풀리면 받은 주소와 머리글 그대로 요청을 보낸다")
    void aNameThatResolvesToAnOutsideAddressIsRequestedAsGiven() throws IOException {
        // given
        List<Map<String, String>> sentHeaders = new ArrayList<>();
        HttpGetter recording = (uri, headers) -> {
            sentHeaders.add(headers);
            return inner.get(uri, headers);
        };
        HttpGetter getter = new PublicOnlyHttpGetter(recording, host -> addresses("203.0.113.10"));
        URI feed = URI.create("https://news.example.kr/RSS/sports.xml?page=1");

        // when
        HttpGetter.Reply reply = getter.get(feed, Map.of("If-None-Match", "\"v1\""));

        // then
        assertThat(reply).isSameAs(OK);
        assertThat(sent).containsExactly(feed);
        assertThat(sentHeaders).containsExactly(Map.of("If-None-Match", "\"v1\""));
    }

    @Test
    @DisplayName("이름이 풀리지 않으면 요청을 보내지 않고 연결 실패로 알린다")
    void aNameThatDoesNotResolveIsReportedAsAConnectionFailure() {
        // given
        HttpGetter getter = new PublicOnlyHttpGetter(inner, host -> {
            throw new UnknownHostException(host);
        });

        // when // then
        assertThatThrownBy(() -> getter.get(URI.create("https://gone.example.kr/"), Map.of()))
                .isInstanceOf(UnknownHostException.class);
        assertThat(sent).isEmpty();
    }

    /** 숫자로 적은 주소들(DNS를 묻지 않는다) */
    private static InetAddress[] addresses(String... literals) throws UnknownHostException {
        InetAddress[] out = new InetAddress[literals.length];
        for (int i = 0; i < literals.length; i++) {
            out[i] = InetAddress.getByName(literals[i]);
        }
        return out;
    }
}
