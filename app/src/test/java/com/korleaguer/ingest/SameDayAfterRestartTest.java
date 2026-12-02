package com.korleaguer.ingest;

import com.korleaguer.client.MlbClient;
import com.korleaguer.support.MutableClock;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.config.AutowireCapableBeanFactory;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.test.context.ActiveProfiles;

import java.time.Duration;
import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 서버를 다시 켜도 같은 날(UTC) 이미 물은 것은 MLB에 다시 묻지 않는다(이슈 #460). 수집기를 새로 만들어(메모리가 빈 상태)
 * 서버를 다시 켠 것을 흉내 낸다. '오늘 물었다'는 DB(mlb_ask)에 있어 새 수집기도 안다.
 * 앱이 뜰 때의 수집부터 요청을 세고 시계를 옮기므로 전용 H2를 쓴다.
 */
@SpringBootTest(properties =
        "spring.datasource.url=jdbc:h2:mem:same-day-after-restart-test;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1")
@ActiveProfiles("test")
class SameDayAfterRestartTest {

    private static final Instant START = Instant.parse("2026-11-01T11:00:00Z");

    @Autowired
    private IngestService ingestService;

    @Autowired
    private AutowireCapableBeanFactory beans;

    @Autowired
    private MlbClient client;

    @Autowired
    private MutableClock clock;

    @TestConfiguration
    static class Scenario {

        @Bean
        @Primary
        MutableClock mutableClock() {
            return new MutableClock(START);
        }
    }

    @Test
    @DisplayName("서버를 다시 켜도 같은 날에는 앞 일정과 한국인 역대 기록을 다시 묻지 않고 다음 날에는 묻는다")
    void restartedIngestDoesNotAskAgainOnTheSameDay() {
        // given
        // 앱을 켠 날 비시즌 따라잡기까지 돌았다: 앞 일정을 받았고, 한국인 역대 기록은 명단 선수와 명단 밖 선수 모두 물었다
        // (샘플에 명단 밖 선수 기록이 없어 저장한 줄은 없고, 물었다는 표시만 남는다)
        ingestService.catchUp(false, true);
        // 서버를 다시 켠 상황: 메모리가 빈 수집기를 새로 만든다
        GameIngest games = beans.createBean(GameIngest.class);
        KoreanRecordsRefresher koreanRecords = beans.createBean(KoreanRecordsRefresher.class);
        clock.advance(Duration.ofHours(1));
        long before = client.requestCount();

        // when // then
        assertThat(games.lookAhead()).isEmpty();
        assertThat(koreanRecords.refresh()).isEmpty();
        assertThat(client.requestCount()).isEqualTo(before);

        // given
        // 다음 날(UTC)
        clock.set(Instant.parse("2026-11-02T00:10:00Z"));

        // when // then
        // 앞 일정은 다시 받는다(1번). 한국인 역대 기록은 명단 선수 6명만 다시 묻는다(명단 밖 선수는 답을 받았으면 다시 묻지 않는다)
        assertThat(games.lookAhead()).startsWith("앞으로 7일 경기");
        assertThat(koreanRecords.refresh()).isEqualTo("한국인 역대 기록 6명");
        assertThat(client.requestCount() - before).isEqualTo(1 + 6);
    }
}
