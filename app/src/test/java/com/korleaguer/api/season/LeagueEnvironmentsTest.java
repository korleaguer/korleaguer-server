package com.korleaguer.api.season;

import com.korleaguer.domain.LeagueAverage;
import com.korleaguer.domain.LeagueAverageRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 리그 단계별 평균 읽기(이슈 #175·#233): 저장된 줄을 그대로 쓰고, 없으면 표준값. MLB는 부르지 않는다(MLB 클라이언트를 모른다).
 * 받아서 저장하는 쪽은 ingest.LeagueAverageRefresherTest
 * <p>
 * 줄을 실제 DB에 넣고 운영 빈으로 읽는다. 읽기만 확인하므로 테스트가 끝나면 되돌린다(@Transactional).
 */
@SpringBootTest
@ActiveProfiles("test")
@Transactional
class LeagueEnvironmentsTest {

    @Autowired
    private LeagueEnvironments leagues;

    @Autowired
    private LeagueAverageRepository averages;

    @BeforeEach
    void clear() {
        // 시작 수집(샘플)이 넣은 줄이 있으면 지운다(테스트가 끝나면 함께 되돌린다)
        averages.deleteAllInBatch();
    }

    @Test
    @DisplayName("저장된 리그 평균이 있으면 그 값을 그대로 쓴다")
    void readsTheStoredRowAsIs() {
        // given
        stored(2026, "AAA", 0.3382, 0.138, 4.99);

        // when // then
        assertThat(leagues.get(2026, "AAA")).isEqualTo(new LeagueEnv(0.3382, 0.138, 4.99));
    }

    @Test
    @DisplayName("저장된 리그 평균이 없으면 표준값을 쓰고 모르는 단계는 뺀다")
    void missingRowFallsBackToTheStandardValues() {
        // given
        stored(2026, "AAA", 0.3382, 0.138, 4.99);

        // when
        Map<String, LeagueEnv> envs = leagues.of(2026, Set.of("AAA", "AA", "XYZ"));

        // then
        assertThat(envs.get("AAA").era()).isEqualTo(4.99);
        // 줄이 없는 더블A는 표준값 그 객체(내 선수 카드가 '못 받음'을 이 객체로 가린다), 모르는 단계는 넣지 않는다
        assertThat(envs.get("AA")).isSameAs(LeagueEnv.STANDARD);
        assertThat(envs).doesNotContainKey("XYZ");

        // when // then
        // 다른 시즌의 줄을 대신 쓰지 않는다
        assertThat(leagues.get(2025, "AAA")).isSameAs(LeagueEnv.STANDARD);
    }

    private void stored(int season, String level, double woba, double runsPerPa, double era) {
        LeagueAverage row = new LeagueAverage(season, level);
        row.update(new LeagueAverage.Values(woba, runsPerPa, era), Instant.parse("2026-11-01T00:00:00Z"));
        averages.save(row);
    }
}
