package com.korleaguer.news;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.zip.GZIPInputStream;

/**
 * JDK HttpClient로 GET. 정직한 User-Agent를 붙이고, 리다이렉트는 따라가지 않으며(robots.txt를 다시 보려고),
 * gzip으로 받아(주고받는 양을 줄이려고) 풀고, 푼 본문 크기를 묶는다.
 * 읽기 시간 제한은 요청을 보낸 때부터 응답 머리와 본문을 다 읽을 때까지 한 번으로 잰다(연결도 그 안에 든다).
 * 머리가 늦게 오면 본문은 남은 시간만큼만 읽는다. 그래서 사람이 화면에서 기다리는 공 영상 주소 찾기도
 * 머리와 본문을 합쳐 제한을 넘겨 기다리지 않는다.
 */
public class JdkHttpGetter implements HttpGetter {

    /**
     * 응답 마감에 본문 스트림을 닫는 타이머. {@code HttpRequest.timeout}은 응답 머리가 올 때까지만 재서,
     * 머리만 보내고 본문을 멈춘 사이트를 만나면 읽기가 끝없이 막힌다. 닫으면 막힌 읽기가 IOException으로 풀린다.
     * 제때 다 읽어 취소한 타이머는 대기열에서 바로 빼서, 끝난 응답 스트림을 마감 시각까지 붙잡지 않는다.
     */
    private static final ScheduledThreadPoolExecutor BODY_DEADLINES = bodyDeadlines();

    private final HttpClient client;
    private final String userAgent;
    private final Duration readTimeout;
    private final int maxBytes;

    public JdkHttpGetter(String userAgent, Duration connectTimeout, Duration readTimeout, int maxBytes) {
        this.client = HttpClient.newBuilder()
                .connectTimeout(connectTimeout)
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
        this.userAgent = userAgent;
        this.readTimeout = readTimeout;
        this.maxBytes = maxBytes;
    }

    @Override
    public Reply get(URI uri, Map<String, String> headers) throws IOException {
        // 머리 기다리기(HttpRequest.timeout, 연결 포함)와 본문 읽기가 같은 마감을 쓴다
        long deadline = System.nanoTime() + readTimeout.toNanos();
        HttpRequest.Builder request = HttpRequest.newBuilder(uri)
                .GET()
                .timeout(readTimeout)
                .header("User-Agent", userAgent)
                .header("Accept-Encoding", "gzip");
        // 부르는 쪽이 Accept를 주지 않으면 피드를 받는다고 본다(사진은 image/*를 준다).
        if (headers.keySet().stream().noneMatch(name -> name.equalsIgnoreCase("Accept"))) {
            request.header("Accept", "application/rss+xml, application/atom+xml, application/xml;q=0.9, "
                    + "text/xml;q=0.9, text/plain;q=0.5, */*;q=0.1");
        }
        headers.forEach(request::setHeader);
        try {
            HttpResponse<InputStream> response = client.send(request.build(),
                    HttpResponse.BodyHandlers.ofInputStream());
            boolean gzip = response.headers().firstValue("Content-Encoding")
                    .map(v -> v.trim().equalsIgnoreCase("gzip")).orElse(false);
            byte[] raw = readBody(response.body(), deadline);
            // 304처럼 본문이 없는 응답에도 Content-Encoding이 붙어 올 수 있어 빈 본문은 풀지 않는다.
            byte[] body = gzip && raw.length > 0 ? gunzip(raw) : raw;
            Map<String, String> replyHeaders = new LinkedHashMap<>();
            response.headers().map().forEach((name, values) -> {
                if (!values.isEmpty()) {
                    replyHeaders.put(name.toLowerCase(Locale.ROOT), values.getFirst());
                }
            });
            return new Reply(response.statusCode(), replyHeaders, body);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("interrupted", e);
        }
    }

    /** 본문을 마감(System.nanoTime 기준)까지만 읽는다. 머리를 받느라 마감이 이미 지났으면 읽지 않고 끝낸다. */
    private byte[] readBody(InputStream body, long deadline) throws IOException {
        try (InputStream in = body) {
            long left = deadline - System.nanoTime();
            if (left <= 0) {
                throw timedOut();
            }
            // 닫기가 읽기를 깨우는 순간 타이머 작업은 아직 끝나지 않았을 수 있어, 닫기 전에 표시를 남긴다
            AtomicBoolean expired = new AtomicBoolean();
            ScheduledFuture<?> timer = BODY_DEADLINES.schedule(() -> {
                expired.set(true);
                closeQuietly(in);
            }, left, TimeUnit.NANOSECONDS);
            try {
                return in.readNBytes(maxBytes);
            } catch (IOException e) {
                if (expired.get()) {
                    throw timedOut();
                }
                throw e;
            } finally {
                timer.cancel(false);
            }
        }
    }

    private HttpTimeoutException timedOut() {
        return new HttpTimeoutException("response not read within " + readTimeout);
    }

    private static ScheduledThreadPoolExecutor bodyDeadlines() {
        ScheduledThreadPoolExecutor timer = new ScheduledThreadPoolExecutor(1,
                Thread.ofPlatform().name("http-body-deadline").daemon().factory());
        timer.setRemoveOnCancelPolicy(true);
        return timer;
    }

    private static void closeQuietly(InputStream in) {
        try {
            in.close();
        } catch (IOException ignored) {
            // 마감으로 끊는 것이라 닫다 난 오류는 볼 것이 없다. 읽던 쪽이 시간 초과로 알린다.
        }
    }

    private byte[] gunzip(byte[] compressed) throws IOException {
        try (InputStream in = new GZIPInputStream(new ByteArrayInputStream(compressed))) {
            return in.readNBytes(maxBytes);
        }
    }
}
