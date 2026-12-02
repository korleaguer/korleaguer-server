package com.korleaguer.news;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.zip.GZIPOutputStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

/**
 * 실제 HTTP로 받는다(이 컴퓨터 안에 띄운 JDK 내장 서버). gzip으로 온 본문만 풀고, 그냥 온 본문은 그대로 둔다.
 * 본문을 보내다 멈춘 사이트는 읽기 시간 제한(여기서는 2초)에 끊는다. 제한은 머리와 본문을 합쳐 한 번만 잰다.
 */
class JdkHttpGetterTest {

    private static final String FEED = "<rss><channel><title>뉴스</title></channel></rss>";

    private HttpServer server;
    private final ExecutorService handlers = Executors.newCachedThreadPool();
    private final CountDownLatch release = new CountDownLatch(1);
    private final JdkHttpGetter getter = new JdkHttpGetter("korleaguer-test", Duration.ofSeconds(2),
            Duration.ofSeconds(2), 1_000_000);

    @BeforeEach
    void startServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/plain", exchange -> {
            byte[] body = FEED.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(body);
            }
        });
        server.createContext("/gzip", exchange -> {
            byte[] body = gzip(FEED.getBytes(StandardCharsets.UTF_8));
            exchange.getResponseHeaders().set("Content-Encoding", "gzip");
            exchange.sendResponseHeaders(200, body.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(body);
            }
        });
        server.createContext("/not-modified", exchange -> {
            exchange.getResponseHeaders().set("Content-Encoding", "gzip");
            exchange.sendResponseHeaders(304, -1);
            exchange.close();
        });
        // 머리와 본문 앞부분만 보내고, 테스트가 끝날 때까지 나머지 본문을 보내지 않는다
        server.createContext("/stall", exchange -> {
            exchange.sendResponseHeaders(200, 1_000);
            OutputStream out = exchange.getResponseBody();
            out.write("<rss>".getBytes(StandardCharsets.UTF_8));
            out.flush();
            try {
                release.await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            exchange.close();
        });
        // 머리를 1.5초 늦게 보내고, 본문은 앞부분만 보낸 뒤 테스트가 끝날 때까지 나머지를 보내지 않는다
        server.createContext("/late-head-stall", exchange -> {
            try {
                Thread.sleep(1_500);
                exchange.sendResponseHeaders(200, 1_000);
                OutputStream out = exchange.getResponseBody();
                out.write("<rss>".getBytes(StandardCharsets.UTF_8));
                out.flush();
                release.await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            exchange.close();
        });
        // 본문 앞부분을 보내고 0.5초 쉰 뒤 나머지를 보낸다. 읽기 시간 제한 안이라 끝까지 읽혀야 한다
        server.createContext("/slow", exchange -> {
            byte[] head = "<rss><channel><title>".getBytes(StandardCharsets.UTF_8);
            byte[] tail = "뉴스</title></channel></rss>".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, head.length + tail.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(head);
                out.flush();
                Thread.sleep(500);
                out.write(tail);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
        server.setExecutor(handlers);
        server.start();
    }

    @AfterEach
    void stopServer() {
        release.countDown();
        server.stop(0);
        handlers.shutdownNow();
    }

    @Test
    @DisplayName("압축하지 않고 보낸 피드는 풀지 않고 그대로 읽는다")
    void plainBodyIsReadAsIs() throws IOException {
        // when
        HttpGetter.Reply reply = getter.get(uri("/plain"), Map.of());

        // then
        assertThat(reply.status()).isEqualTo(200);
        assertThat(new String(reply.body(), StandardCharsets.UTF_8)).isEqualTo(FEED);
    }

    @Test
    @DisplayName("gzip으로 보낸 피드는 풀어서 읽는다")
    void gzipBodyIsUnzipped() throws IOException {
        // when
        HttpGetter.Reply reply = getter.get(uri("/gzip"), Map.of());

        // then
        assertThat(reply.status()).isEqualTo(200);
        assertThat(new String(reply.body(), StandardCharsets.UTF_8)).isEqualTo(FEED);
    }

    @Test
    @DisplayName("본문 없는 304 응답은 gzip 표시가 붙어 와도 빈 본문으로 읽는다")
    void emptyNotModifiedReplyWithGzipHeaderIsEmpty() throws IOException {
        // when
        HttpGetter.Reply reply = getter.get(uri("/not-modified"), Map.of());

        // then
        assertThat(reply.status()).isEqualTo(304);
        assertThat(reply.body()).isEmpty();
    }

    @Test
    @DisplayName("머리만 보내고 본문을 멈춘 사이트는 읽기 시간 제한이 지나면 시간 초과 오류로 끝난다")
    void stalledBodyFailsAfterReadTimeout() {
        // when // then
        assertTimeoutPreemptively(Duration.ofSeconds(6), () ->
                assertThatThrownBy(() -> getter.get(uri("/stall"), Map.of()))
                        .isInstanceOf(HttpTimeoutException.class));
    }

    @Test
    @DisplayName("머리를 늦게 보내고 본문도 멈춘 사이트는 머리와 본문을 합친 읽기 시간 제한 안에 끝난다")
    void lateHeadAndStalledBodyFailWithinOneReadTimeout() {
        // given
        long start = System.nanoTime();

        // when
        Throwable thrown = catchThrowable(() -> getter.get(uri("/late-head-stall"), Map.of()));
        Duration took = Duration.ofNanos(System.nanoTime() - start);

        // then
        assertThat(thrown).isInstanceOf(HttpTimeoutException.class);
        // 머리 1.5초 + 본문 2초(제한을 따로 걸 때)인 3.5초가 아니라 제한 2초 무렵에 끝나야 한다
        assertThat(took).isLessThan(Duration.ofMillis(3_000));
    }

    @Test
    @DisplayName("본문을 보내다 잠깐 쉬어도 읽기 시간 제한 안에 다 오면 끝까지 읽는다")
    void slowBodyWithinReadTimeoutIsReadFully() throws IOException {
        // when
        HttpGetter.Reply reply = getter.get(uri("/slow"), Map.of());

        // then
        assertThat(reply.status()).isEqualTo(200);
        assertThat(new String(reply.body(), StandardCharsets.UTF_8)).isEqualTo(FEED);
    }

    private URI uri(String path) {
        return URI.create("http://127.0.0.1:" + server.getAddress().getPort() + path);
    }

    private static byte[] gzip(byte[] plain) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (GZIPOutputStream out = new GZIPOutputStream(bytes)) {
            out.write(plain);
        }
        return bytes.toByteArray();
    }
}
