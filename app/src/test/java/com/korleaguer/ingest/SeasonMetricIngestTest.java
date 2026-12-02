package com.korleaguer.ingest;

import com.korleaguer.api.screen.BaseballQueryService;
import com.korleaguer.api.season.SeasonReport;
import com.korleaguer.api.season.SeasonTier;
import com.korleaguer.client.MlbClient;
import com.korleaguer.config.ResponseCaches;
import com.korleaguer.domain.IngestLog;
import com.korleaguer.domain.Player;
import com.korleaguer.domain.PlayerRepository;
import com.korleaguer.domain.PlayerSeasonMetric;
import com.korleaguer.domain.PlayerSeasonMetricRepository;
import com.korleaguer.support.FreshStart;
import com.korleaguer.support.MutableClock;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.test.context.ActiveProfiles;

import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 비시즌 따라잡기(lookAhead)가 시즌 성적표용 시즌 합계·고급 지표를 받는지, 하루 한 번만 묻는지 확인한다(샘플 모드).
 * 앱이 뜰 때의 따라잡기(lookAhead 없음)는 받지 않는다.
 * 테스트마다 표를 비우고 앱이 뜰 때의 수집을 다시 돌려 막 뜬 앱과 같은 상태에서 시작한다(FreshStart).
 * 비시즌 따라잡기가 먼저 필요한 테스트는 그 안에서 부른다.
 */
@SpringBootTest(properties =
        "spring.datasource.url=jdbc:h2:mem:season-metric-test;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1")
@ActiveProfiles("test")
class SeasonMetricIngestTest {

    private static final Instant START = Instant.parse("2026-11-01T11:00:00Z");

    @Autowired
    private IngestService ingestService;

    @Autowired
    private PlayerRepository players;

    @Autowired
    private PlayerSeasonMetricRepository metrics;

    @Autowired
    private MlbClient client;

    @Autowired
    private MutableClock clock;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private StartupIngest startup;

    @Autowired
    private ResponseCaches responseCaches;

    @Autowired
    private BaseballQueryService queryService;

    @TestConfiguration
    static class Scenario {

        @Bean
        @Primary
        MutableClock mutableClock() {
            return new MutableClock(START);
        }
    }

    @BeforeEach
    void startFresh() {
        FreshStart.reset(jdbc, clock, START, responseCaches, startup);
    }

    @Test
    @DisplayName("앱이 뜰 때의 따라잡기만으로는 시즌 지표를 받지 않는다")
    void startupCatchUpDoesNotFetchMetrics() {
        // when // then
        assertThat(metrics.count()).isZero();
    }

    @Test
    @DisplayName("비시즌 따라잡기를 하면 여섯 명의 시즌 합계와 지표가 저장된다")
    void offSeasonCatchUpStoresTotalsAndMetrics() {
        // when
        IngestLog log = ingestService.catchUp(false, true);

        // then
        assertThat(log.getMessage()).contains("시즌 지표 6명");
        PlayerSeasonMetric lee = metric("이정후", 2026, PlayerSeasonMetric.Group.HITTING);
        assertThat(lee.getPlateAppearances()).isEqualTo(579);
        assertThat(lee.getWrcPlus()).isEqualTo(101.8);
        assertThat(lee.getWar()).isEqualTo(0.97);
        assertThat(lee.getInningsOuts()).isNull();
        assertThat(metric("이정후", 2025, PlayerSeasonMetric.Group.HITTING).getWar()).isEqualTo(2.0);

        PlayerSeasonMetric go = metric("고우석", 2026, PlayerSeasonMetric.Group.PITCHING);
        assertThat(go.getInningsOuts()).isEqualTo(12);
        assertThat(go.getGamesStarted()).isZero();
        assertThat(go.getEraMinus()).isEqualTo(216.1);

        // 앞 3시즌 중 메이저 기록이 있는 시즌만 줄이 생긴다(김하성 2025는 샘플에 없다)
        long kim = players.findByNameKo("김하성").orElseThrow().getId();
        assertThat(metrics.findSeasons(List.of(kim), 2023, 2026))
                .extracting(PlayerSeasonMetric::getSeason)
                .containsExactlyInAnyOrder(2023, 2024, 2026);
    }

    @Test
    @DisplayName("같은 날 다시 따라잡으면 시즌 지표를 또 묻지 않는다")
    void sameDayIsNotAskedAgain() {
        // given
        ingestService.catchUp(false, true);
        long before = client.requestCount();

        // when
        IngestLog log = ingestService.catchUp(false, true);

        // then
        assertThat(client.requestCount()).isEqualTo(before);
        assertThat(log.getMessage()).doesNotContain("시즌 지표");
    }

    @Test
    @DisplayName("다음 날이 되면 시즌 지표를 다시 받는다")
    void nextDayAsksAgain() {
        // given
        ingestService.catchUp(false, true);
        clock.set(START.plus(Duration.ofDays(1)));

        // when
        IngestLog log = ingestService.catchUp(false, true);

        // then
        assertThat(log.getMessage()).contains("시즌 지표 6명");
        assertThat(metric("송성문", 2026, PlayerSeasonMetric.Group.HITTING).getFetchedAt()).isEqualTo(clock.instant());
    }

    @Test
    @DisplayName("비시즌 홈은 시즌 지표로 선수를 판정해 잘한 순으로 늘어놓는다")
    void offSeasonHomeJudgesWithTheMetrics() {
        // given
        ingestService.catchUp(false, true);

        // when
        // 샘플 지표: 이정후 579타석 wRC+ 101.8, 송성문 154타석 wRC+ 57.9, 김하성 앞 시즌 주전·147타석,
        // 고우석·배지환은 마이너가 더 많다. 김혜성은 샘플 마이너 경기가 2경기뿐이라 출전이 적었던 시즌이다.
        List<SeasonReport> report = queryService.home().offseason().report();

        // then
        assertThat(report).extracting(r -> tierOf(report, r.playerId()))
                .isSortedAccordingTo(Comparator.naturalOrder());
        assertThat(tierOf(report, id("이정후"))).isEqualTo(SeasonTier.SOLID);
        assertThat(tierOf(report, id("송성문"))).isEqualTo(SeasonTier.POOR);
        assertThat(tierOf(report, id("김하성"))).isEqualTo(SeasonTier.POOR);
        assertThat(tierOf(report, id("고우석"))).isEqualTo(SeasonTier.MINORS);
        assertThat(tierOf(report, id("배지환"))).isEqualTo(SeasonTier.MINORS);
        assertThat(tierOf(report, id("김혜성"))).isEqualTo(SeasonTier.SHORT);
        SeasonReport lee = reportOf(report, "이정후");
        assertThat(lee.war()).isEqualTo(1.0);
        assertThat(lee.label()).isEqualTo("제 몫 한 시즌");

        // 시즌 wRC+·ERA+(이슈 #179): 이정후는 공식 wRC+ 101.8 반올림. 배지환·고우석은 숫자 칸과 같은 트리플A 합계를
        // 리그 평균(샘플은 팀 합계가 없어 표준값)과 견준다. 배지환 80타수 22안타 2홈런 5볼넷 → 91,
        // 고우석 14이닝 2자책(1.29)은 표준 평균자책점 4.20 대비 327이라 상한 300
        assertThat(lee).extracting(SeasonReport::wrcPlus, SeasonReport::eraPlus, SeasonReport::statLevelKo)
                .containsExactly(102, null, null);
        assertThat(reportOf(report, "배지환")).extracting(SeasonReport::wrcPlus, SeasonReport::eraPlus,
                SeasonReport::statLevelKo).containsExactly(91, null, "트리플A");
        assertThat(reportOf(report, "고우석")).extracting(SeasonReport::wrcPlus, SeasonReport::eraPlus,
                SeasonReport::statLevelKo).containsExactly(null, 300, "트리플A");
    }

    @Test
    @DisplayName("올 시즌 지표는 이미 WAR까지 저장돼 있어도 다음 날 다시 받아 새 값으로 바꾼다")
    void currentSeasonMetricsAreFetchedAgainEvenWhenSaved() {
        // given
        ingestService.catchUp(false, true);
        // 이정후 2026 줄에 지난번에 받은 값처럼 다른 지표를 넣어 둔다(MLB 샘플은 wRC+ 101.8, WAR 0.97)
        PlayerSeasonMetric stale = metric("이정후", 2026, PlayerSeasonMetric.Group.HITTING);
        stale.updateMetrics(80.0, null, 0.5);
        metrics.save(stale);
        clock.set(START.plus(Duration.ofDays(1)));

        // when
        IngestLog log = ingestService.catchUp(false, true);

        // then
        assertThat(log.getMessage()).contains("시즌 지표 6명");
        PlayerSeasonMetric lee = metric("이정후", 2026, PlayerSeasonMetric.Group.HITTING);
        assertThat(lee.getWrcPlus()).isEqualTo(101.8);
        assertThat(lee.getWar()).isEqualTo(0.97);
    }

    private long id(String nameKo) {
        return players.findByNameKo(nameKo).orElseThrow().getId();
    }

    private SeasonReport reportOf(List<SeasonReport> report, String nameKo) {
        long playerId = id(nameKo);
        return report.stream().filter(r -> r.playerId() == playerId).findFirst().orElseThrow();
    }

    private static SeasonTier tierOf(List<SeasonReport> report, long playerId) {
        return report.stream().filter(r -> r.playerId() == playerId).findFirst().orElseThrow().tier();
    }

    private PlayerSeasonMetric metric(String nameKo, int season, PlayerSeasonMetric.Group group) {
        Player player = players.findByNameKo(nameKo).orElseThrow();
        return metrics.find(player.getId(), season, group).orElseThrow();
    }
}
