package com.korleaguer.ingest;

import com.korleaguer.client.MlbClient;
import com.korleaguer.client.MlbSeasonSplit;
import com.korleaguer.client.SampleMlbClient;
import com.korleaguer.domain.IngestLog;
import com.korleaguer.domain.PlayerRepository;
import com.korleaguer.support.MutableClock;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.test.context.ActiveProfiles;
import tools.jackson.databind.json.JsonMapper;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 같은 날 선수·묶음(타격·투구)마다 MLB 시즌별 기록(yearByYear)을 한 번만 받는다(이슈 #345).
 * MLB 안 위치, 한국인 역대 기록, 비시즌 시즌 지표가 모두 같은 응답을 쓴다.
 */
@SpringBootTest(properties =
        "spring.datasource.url=jdbc:h2:mem:year-by-year-once-test;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1")
@ActiveProfiles("test")
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class YearByYearOncePerDayTest {

    private static final Instant START = Instant.parse("2026-11-01T11:00:00Z");
    /** (MLB 번호, 묶음) → yearByYear 요청 수 */
    private static final Map<String, AtomicInteger> CALLS = new ConcurrentHashMap<>();

    @Autowired
    private IngestService ingestService;

    @Autowired
    private PlayerRepository players;

    @Autowired
    private MutableClock clock;

    @TestConfiguration
    static class Scenario {

        @Bean
        @Primary
        MutableClock mutableClock() {
            return new MutableClock(START);
        }

        @Bean
        @Primary
        MlbClient countingYearByYear(JsonMapper jsonMapper) {
            return new SampleMlbClient(jsonMapper) {
                @Override
                public List<MlbSeasonSplit> getYearByYear(long personId, Group group) {
                    CALLS.computeIfAbsent(personId + "/" + group, k -> new AtomicInteger()).incrementAndGet();
                    return super.getYearByYear(personId, group);
                }
            };
        }
    }

    @Test
    @DisplayName("앱이 뜰 때와 같은 날 비시즌 따라잡기에서 세 갱신이 돌아도 선수마다 한 번만 받는다")
    @Order(1)
    void threeRefreshersShareOneRequestPerPlayer() {
        // given
        // 앱이 뜰 때의 따라잡기가 MLB 안 위치와 한국인 역대 기록을 이미 받았다

        // when
        // 같은 날 비시즌 따라잡기: 시즌 지표까지 돈다
        IngestLog log = ingestService.catchUp(false, true);

        // then
        assertThat(log.getMessage()).contains("시즌 지표 6명");
        assertThat(rosterCalls()).hasSize(6).allSatisfy((key, count) -> assertThat(count).as(key).isEqualTo(1));
        assertThat(CALLS.values()).allSatisfy(count -> assertThat(count.get()).isEqualTo(1));
    }

    @Test
    @DisplayName("다음 날에는 명단 선수마다 다시 한 번 받는다")
    @Order(2)
    void nextDayAsksOnceMore() {
        // given
        clock.set(START.plus(Duration.ofDays(1)));

        // when
        IngestLog log = ingestService.catchUp(false, true);

        // then
        assertThat(log.getMessage()).contains("MLB 안 위치 6명", "한국인 역대 기록 6명", "시즌 지표 6명");
        assertThat(rosterCalls()).hasSize(6).allSatisfy((key, count) -> assertThat(count).as(key).isEqualTo(2));
    }

    /** 명단 선수(MLB 번호 있는 선수)의 요청 수. 명단 밖 선수(korean-mlb.yml)는 처음 한 번만 묻는다 */
    private Map<String, Integer> rosterCalls() {
        Map<String, Integer> result = new TreeMap<>();
        players.findByMlbIdIsNotNull().forEach(p -> CALLS.forEach((key, count) -> {
            if (key.startsWith(p.getMlbId() + "/")) {
                result.put(key, count.get());
            }
        }));
        return result;
    }
}
