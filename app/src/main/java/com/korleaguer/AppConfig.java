package com.korleaguer;

import com.korleaguer.config.DataMode;
import com.korleaguer.config.KoreanMlbProperties;
import com.korleaguer.config.KorleaguerProperties;
import com.korleaguer.config.MinorTeamProperties;
import com.korleaguer.config.NewsProperties;
import com.korleaguer.config.RosterProperties;
import com.korleaguer.posting.PostingProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.cache.annotation.EnableCaching;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 캐시는 지금 메모리(Caffeine)에 둔다. 설정은 application.properties의 spring.cache.*.
 * 보이는 것이 실제로 바뀔 때만 비우고(ResponseCaches), 비운 뒤와 따라잡기 뒤에 CacheWarmer가 다시 채운다.
 * 서버를 여러 대로 늘리면 Redis로 바꿀 자리다(spring-boot-starter-data-redis + spring.cache.type=redis).
 */
@Configuration
@EnableCaching
@EnableScheduling
@EnableConfigurationProperties({KorleaguerProperties.class, RosterProperties.class, PostingProperties.class,
        NewsProperties.class, MinorTeamProperties.class, KoreanMlbProperties.class})
public class AppConfig {

    private static final Logger log = LoggerFactory.getLogger(AppConfig.class);

    /**
     * 데이터 출처(korleaguer.data-source: 실제 MLB 또는 샘플). 외부 호출(client)의 MLB 클라이언트 고르기, 지금 시즌 정하기(core),
     * 응답의 dataMode(api)가 함께 쓰므로 모듈을 묶는 여기에 둔다
     */
    @Bean
    public DataMode dataMode(KorleaguerProperties properties) {
        DataMode mode = DataMode.resolve(properties.dataSource());
        log.info("data source: {}", mode.value());
        return mode;
    }

    /**
     * 서버의 모든 지금 시각(운영 코드는 이 빈만 읽는다, ClockArchitectureTest). 테스트는 이 빈을 바꿔 시각을 고정한다.
     * korleaguer.clock-start(ISO 시각)가 있으면 시계가 그 시각에서 출발해 실제 속도로 흐른다. 로컬에서 개막 전날로 옮겨
     * 시즌 전환을 미리 돌려 볼 때만 쓰고(README '시즌 전환 미리 돌려 보기'), 운영은 비워 둔다.
     */
    @Bean
    public Clock clock(@Value("${korleaguer.clock-start:}") String clockStart) {
        Clock system = Clock.systemUTC();
        if (clockStart.isBlank()) {
            return system;
        }
        Instant start;
        try {
            start = Instant.parse(clockStart);
        } catch (DateTimeParseException e) {
            throw new IllegalArgumentException(
                    "korleaguer.clock-start must be an ISO instant such as 2027-03-23T13:00:00Z: " + clockStart, e);
        }
        log.warn("clock moved: starts at {} instead of the real time (local dry runs only)", start);
        return Clock.offset(system, Duration.between(system.instant(), start));
    }

    /**
     * 뒤에서 도는 일(앱 시작 때 따라잡기, 사진 받기, 응답 캐시 채우기). 일마다 가상 스레드 하나를 쓰고, 로그의 스레드 칸에
     * background-0, background-1처럼 찍히게 이름을 붙인다. 앱이 내려갈 때 멈춘다.
     */
    @Bean(destroyMethod = "shutdownNow")
    public ExecutorService ingestExecutor() {
        return Executors.newThreadPerTaskExecutor(Thread.ofVirtual().name("background-", 0).factory());
    }
}
