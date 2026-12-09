package com.korleaguer.client;

import com.korleaguer.config.KorleaguerProperties;
import com.korleaguer.config.NewsProperties;
import com.korleaguer.news.HttpGetter;
import com.korleaguer.news.JdkHttpGetter;
import com.korleaguer.news.PoliteFetcher;
import com.korleaguer.news.PublicOnlyHttpGetter;
import com.korleaguer.video.PlayVideoFinder;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Clock;
import java.time.Duration;

/**
 * 경기 상세의 공 하나 영상(Baseball Savant). 뉴스 수집과 따로 PoliteFetcher를 둔다:
 * PoliteFetcher는 한 번에 하나씩만 받아서, 뉴스를 받는 동안 사용자 요청이 기다리지 않게 한다.
 * 영상 페이지는 크지 않아(90KB 안팎) 본문을 512KB까지만 받는다. 사람이 기다리는 요청이라 짧게,
 * 연결은 3초 안에 맺고 요청 하나는 연결부터 본문을 다 읽을 때까지 5초 안에 끝낸다.
 */
@Configuration
public class VideoConfig {

    private static final int MAX_PAGE_BYTES = 512 * 1024;

    @Bean
    public PlayVideoFinder savantClips(KorleaguerProperties properties, NewsProperties news, Clock clock) {
        // 리다이렉트가 서버 안쪽을 가리켜도 요청하지 않는다(이슈 #550)
        HttpGetter http = new PublicOnlyHttpGetter(new JdkHttpGetter(properties.mlb().userAgent(),
                Duration.ofSeconds(3), Duration.ofSeconds(5), MAX_PAGE_BYTES));
        return new SavantClips(new PoliteFetcher(http, news.robotsAgents(), clock, VideoConfig::sleep));
    }

    private static void sleep(Duration duration) {
        try {
            Thread.sleep(duration);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
