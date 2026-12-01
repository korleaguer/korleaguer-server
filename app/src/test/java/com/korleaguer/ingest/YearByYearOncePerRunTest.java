package com.korleaguer.ingest;

import com.korleaguer.client.MlbSeasonSplit;
import com.korleaguer.client.SampleMlbClient;
import com.korleaguer.domain.IngestLog;
import com.korleaguer.domain.PlayerRepository;
import com.korleaguer.support.MutableClock;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.test.annotation.DirtiesContext;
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
 * 수집 한 번에 선수·묶음(타격·투구)마다 MLB 시즌별 기록(yearByYear)을 한 번만 받는다(이슈 #345).
 * MLB 안 위치, 한국인 역대 기록, 비시즌 시즌 지표가 모두 같은 응답을 쓴다.
 * 앱이 뜰 때의 수집부터 요청을 세므로, 다른 테스트가 먼저 채운 공용 DB가 아니라 전용 H2를 쓴다.
 * 테스트마다 빈 DB에서 앱을 새로 띄우고, 요청 수도 그 앱의 클라이언트가 처음부터 센다(까닭은 PlayerMovesIngestTest 주석).
 */
@SpringBootTest(properties =
        "spring.datasource.url=jdbc:h2:mem:year-by-year-once-per-run-test;MODE=MySQL;DATABASE_TO_LOWER=TRUE")
@ActiveProfiles("test")
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
class YearByYearOncePerRunTest {

    private static final Instant START = Instant.parse("2026-11-01T11:00:00Z");

    @Autowired
    private IngestService ingestService;

    @Autowired
    private PlayerRepository players;

    @Autowired
    private MutableClock clock;

    @Autowired
    private CountingClient client;

    /** yearByYear 요청을 (MLB 번호, 묶음)마다 세는 샘플 클라이언트. 앱을 띄울 때마다 새로 만들어 0부터 센다 */
    static class CountingClient extends SampleMlbClient {

        /** (MLB 번호, 묶음) → yearByYear 요청 수 */
        final Map<String, AtomicInteger> calls = new ConcurrentHashMap<>();

        CountingClient(JsonMapper jsonMapper) {
            super(jsonMapper);
        }

        @Override
        public List<MlbSeasonSplit> getYearByYear(long personId, Group group) {
            calls.computeIfAbsent(personId + "/" + group, k -> new AtomicInteger()).incrementAndGet();
            return super.getYearByYear(personId, group);
        }
    }

    @TestConfiguration
    static class Scenario {

        @Bean
        @Primary
        MutableClock mutableClock() {
            return new MutableClock(START);
        }

        @Bean
        @Primary
        CountingClient countingYearByYear(JsonMapper jsonMapper) {
            return new CountingClient(jsonMapper);
        }
    }

    @Test
    @DisplayName("앱이 뜰 때의 수집에서 MLB 안 위치와 한국인 역대 기록이 선수마다 한 번만 받는다")
    void startupAsksOncePerPlayer() {
        // when // then
        // 앱이 뜰 때의 수집이 두 갱신을 이미 돌렸다. 명단 밖 선수(korean-mlb.yml)도 한 번씩이다
        assertThat(rosterCalls()).hasSize(6).allSatisfy((key, count) -> assertThat(count).as(key).isEqualTo(1));
        assertThat(client.calls.values()).allSatisfy(count -> assertThat(count.get()).isEqualTo(1));
    }

    @Test
    @DisplayName("다음 날 비시즌 수집에서 세 갱신이 모두 돌아도 명단 선수마다 한 번만 더 받는다")
    void threeRefreshersShareOneRequestPerPlayer() {
        // given
        clock.set(START.plus(Duration.ofDays(1)));

        // when
        IngestLog log = ingestService.catchUp(false, true);

        // then
        assertThat(log.getMessage()).contains("시즌 지표 6명", "MLB 안 위치 6명", "한국인 역대 기록 6명");
        assertThat(rosterCalls()).hasSize(6).allSatisfy((key, count) -> assertThat(count).as(key).isEqualTo(2));
    }

    /** 명단 선수(MLB 번호 있는 선수)의 요청 수. 명단 밖 선수(korean-mlb.yml)는 처음 한 번만 묻는다 */
    private Map<String, Integer> rosterCalls() {
        Map<String, Integer> result = new TreeMap<>();
        players.findByMlbIdIsNotNull().forEach(p -> client.calls.forEach((key, count) -> {
            if (key.startsWith(p.getMlbId() + "/")) {
                result.put(key, count.get());
            }
        }));
        return result;
    }
}
