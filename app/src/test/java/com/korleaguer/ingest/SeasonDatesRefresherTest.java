package com.korleaguer.ingest;

import com.korleaguer.client.MlbApiException;
import com.korleaguer.client.MlbBlockedException;
import com.korleaguer.client.MlbSeason;
import com.korleaguer.client.SampleMlbClient;
import com.korleaguer.config.CurrentSeason;
import com.korleaguer.domain.MlbAsk;
import com.korleaguer.domain.MlbAskRepository;
import com.korleaguer.domain.SeasonDates;
import com.korleaguer.domain.SeasonDatesRepository;
import com.korleaguer.support.CommittedDbTest;
import com.korleaguer.support.MutableClock;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 시즌 날짜 받기: 올해 개막일 전에는 올해 날짜, 정규시즌이 끝난 뒤에는 내년 날짜를 하루 한 번. 시즌 중·오늘 받은 뒤엔 묻지 않음,
 * 발표 전인 해, 실패하면 다음 실행에 다시, 403/429 중단, 시즌을 고정하면 묻지 않음.
 * 시즌 날짜는 실제 DB에 저장하고 DB에서 다시 읽어 본다(저장을 되돌리지 않는다). MLB만 가짜다.
 * 지금 시즌(CurrentSeason)은 기억한 값을 버리는지 보려고 mock으로 둔다. 시즌 날짜 표는 샘플 수집이 줄을 넣지 않아(샘플은 시즌을 고정한다)
 * 테스트 앞뒤로 통째로 비우고, 물은 기록(mlb_ask)은 시즌 날짜 표시만 앞뒤로 지운다.
 */
@CommittedDbTest
class SeasonDatesRefresherTest {

    // 미국 동부 2027-01-15 07:00. 올해(2027) 개막일 전이고 아직 받지 않았다.
    private static final Instant NOW = Instant.parse("2027-01-15T12:00:00Z");
    private static final MlbSeason SEASON_2026 = new MlbSeason("2026", "2026-03-25", "2026-09-27", "2026-10-28");
    private static final MlbSeason SEASON_2027 = new MlbSeason("2027", "2027-03-25", "2027-09-26", "2027-10-31");

    private static final List<Integer> YEARS = List.of(2026, 2027);

    @Autowired
    private MlbAskRepository asks;

    private final MutableClock clock = new MutableClock(NOW);
    private final CurrentSeason currentSeason = mock(CurrentSeason.class);
    private final List<Integer> asked = new ArrayList<>();

    /** 물은 해를 적어 두는 샘플 클라이언트. failYears는 5xx, blockYears는 403을 흉내 낸다. */
    private Set<Integer> failYears = Set.of();
    private Set<Integer> blockYears = Set.of();
    private SampleMlbClient client = client(List.of(SEASON_2026, SEASON_2027));

    private SeasonDatesRefresher refresher;

    @Autowired
    private SeasonDatesRepository seasonDates;

    @Autowired
    private SeasonDatesWriter writer;

    @BeforeEach
    void setUp() {
        clearStored();
        refresher = new SeasonDatesRefresher(client, seasonDates, writer, currentSeason, asks, clock);
    }

    @AfterEach
    void tearDown() {
        clearStored();
    }

    private void clearStored() {
        seasonDates.deleteAllInBatch();
        asks.deleteAll(asks.findAll().stream().filter(ask -> ask.getSubject() == MlbAsk.Subject.SEASON_DATES).toList());
    }

    @Test
    @DisplayName("개막 전에는 올해 날짜만 하루 한 번 받는다")
    void asksOnlyThisYearOncePerUtcDayBeforeOpeningDay() {
        // when // then
        assertThat(refresher.refresh()).isEqualTo("시즌 날짜 2027");
        assertThat(asked).containsExactly(2027);
        SeasonDates saved = seasonDates.findById(2027).orElseThrow();
        assertThat(saved.getRegularSeasonStart()).isEqualTo(LocalDate.of(2027, 3, 25));
        assertThat(saved.getRegularSeasonEnd()).isEqualTo(LocalDate.of(2027, 9, 26));
        assertThat(saved.getFetchedAt()).isEqualTo(NOW);
        // 새 개막일을 바로 쓰도록 지금 시즌이 기억한 값을 버린다.
        verify(currentSeason).forget();

        // given
        // 같은 날(UTC) 다시 돌면 묻지 않는다.
        clock.advance(Duration.ofHours(10));

        // when // then
        assertThat(refresher.refresh()).isEmpty();
        assertThat(asked).hasSize(1);

        // given
        // 다음 날(UTC): 개막 전에는 MLB가 날짜를 바꿀 수 있어 다시 받는다.
        Instant nextDay = Instant.parse("2027-01-16T00:00:00Z");
        clock.set(nextDay);

        // when
        refresher.refresh();

        // then
        assertThat(asked).containsExactly(2027, 2027);
        assertThat(seasonDates.findById(2027).orElseThrow().getFetchedAt()).isEqualTo(nextDay);
    }

    @Test
    @DisplayName("정규시즌이 이어지는 동안에는 시즌 날짜를 묻지 않는다")
    void noRequestsDuringTheRegularSeason() {
        // given
        // 2026-07-01: 올해(2026) 개막일이 지났고 정규시즌(9/27까지)이 이어진다. 날짜는 오래전에 받았다.
        clock.set(Instant.parse("2026-07-01T12:00:00Z"));
        seasonDates.save(fetchedAt(2026, "2026-01-02T00:00:00Z"));

        // when // then
        assertThat(refresher.refresh()).isEmpty();

        // given
        // 정규시즌 마지막 날(미국 날짜)까지는 묻지 않는다.
        clock.set(Instant.parse("2026-09-27T23:00:00Z"));

        // when // then
        assertThat(refresher.refresh()).isEmpty();
        assertThat(asked).isEmpty();
    }

    @Test
    @DisplayName("정규시즌이 끝나면 내년 날짜를 하루 한 번 받고 지금 시즌은 그대로 둔다")
    void asksNextYearOncePerUtcDayAfterTheRegularSeason() {
        // given
        // 2026-11-10: 올해 정규시즌이 끝났다. 비시즌 홈의 '개막까지 남은 날'에 쓰려고 내년(2027) 날짜를 받는다.
        clock.set(Instant.parse("2026-11-10T03:00:00Z"));
        seasonDates.save(fetchedAt(2026, "2026-01-02T00:00:00Z"));

        // when // then
        assertThat(refresher.refresh()).isEqualTo("시즌 날짜 2027");
        SeasonDates nextYear = seasonDates.findById(2027).orElseThrow();
        assertThat(nextYear.getRegularSeasonStart()).isEqualTo(LocalDate.of(2027, 3, 25));
        assertThat(nextYear.getFetchedAt()).isEqualTo(Instant.parse("2026-11-10T03:00:00Z"));
        // 내년 날짜는 지금 시즌을 바꾸지 못하니 기억한 시즌을 버리지 않는다.
        verify(currentSeason, never()).forget();

        // given
        // 같은 날(UTC) 다시 돌면 묻지 않는다.
        clock.set(Instant.parse("2026-11-10T20:00:00Z"));

        // when // then
        assertThat(refresher.refresh()).isEmpty();
        assertThat(asked).containsExactly(2027);

        // given
        // 다음 날(UTC): 어제 받은 값이라 다시 받는다(MLB가 날짜를 바꿀 수 있다).
        clock.set(Instant.parse("2026-11-11T03:00:00Z"));

        // when // then
        assertThat(refresher.refresh()).isEqualTo("시즌 날짜 2027");
        assertThat(asked).containsExactly(2027, 2027);
        assertThat(seasonDates.findById(2027).orElseThrow().getFetchedAt())
                .isEqualTo(Instant.parse("2026-11-11T03:00:00Z"));
    }

    @Test
    @DisplayName("오늘 받은 시즌 날짜는 앱을 다시 띄워도 묻지 않는다")
    void yearFetchedTodayIsNotAskedAfterRestart() {
        // given
        // 앱을 다시 띄운 상황: 2027은 오늘(UTC) 이미 받았다.
        seasonDates.save(fetchedAt(2027, "2027-01-15T00:30:00Z"));

        // when // then
        assertThat(refresher.refresh()).isEmpty();
        assertThat(asked).isEmpty();
    }

    @Test
    @DisplayName("아직 발표되지 않은 해는 저장하지 않고 그날 다시 묻지 않는다")
    void unannouncedYearIsNotSavedAndNotAskedAgainToday() {
        // given
        client = client(List.of(SEASON_2026));
        refresher = new SeasonDatesRefresher(client, seasonDates, writer, currentSeason, asks, clock);

        // when // then
        assertThat(refresher.refresh()).isEqualTo("시즌 날짜 발표 전 2027");
        assertThat(seasonDates.findById(2027)).isEmpty();

        // given
        clock.advance(Duration.ofHours(1));

        // when // then
        assertThat(refresher.refresh()).isEmpty();
        assertThat(asked).containsExactly(2027);
    }

    @Test
    @DisplayName("발표 전인 해를 물은 날은 앱을 다시 띄워도 그날 다시 묻지 않는다")
    void unannouncedYearIsNotAskedAgainAfterRestart() {
        // given
        client = client(List.of(SEASON_2026));
        new SeasonDatesRefresher(client, seasonDates, writer, currentSeason, asks, clock).refresh();
        // 앱을 다시 띄운 상황: 수집기를 새로 만든다
        SeasonDatesRefresher restarted = new SeasonDatesRefresher(client, seasonDates, writer, currentSeason, asks, clock);
        clock.advance(Duration.ofHours(1));

        // when // then
        assertThat(restarted.refresh()).isEmpty();
        assertThat(asked).containsExactly(2027);

        // given
        // 다음 날(UTC)에는 다시 묻는다
        clock.set(Instant.parse("2027-01-16T00:00:00Z"));

        // when // then
        assertThat(restarted.refresh()).isEqualTo("시즌 날짜 발표 전 2027");
        assertThat(asked).containsExactly(2027, 2027);
    }

    @Test
    @DisplayName("시즌 날짜를 받지 못하면 다음 실행에서 다시 묻는다")
    void failureIsAskedAgainNextRun() {
        // given
        failYears = Set.of(2027);

        // when // then
        assertThat(refresher.refresh()).isEqualTo("시즌 날짜 실패 2027");
        assertThat(seasonDates.findAllById(YEARS)).isEmpty();

        // given
        // 다음 실행(12분 뒤) 다시 묻는다.
        failYears = Set.of();
        clock.advance(Duration.ofMinutes(12));

        // when // then
        assertThat(refresher.refresh()).isEqualTo("시즌 날짜 2027");
        assertThat(asked).containsExactly(2027, 2027);
        assertThat(seasonDates.findById(2027)).isPresent();
    }

    @Test
    @DisplayName("MLB가 요청을 막으면 아무것도 저장하지 않고 멈춘다")
    void blockedStopsTheRun() {
        // given
        blockYears = Set.of(2027);

        // when // then
        assertThatThrownBy(() -> refresher.refresh()).isInstanceOf(MlbBlockedException.class);
        assertThat(asked).containsExactly(2027);
        assertThat(seasonDates.findAllById(YEARS)).isEmpty();
    }

    @Test
    @DisplayName("시즌을 고정해 두면 시즌 날짜를 묻지 않는다")
    void fixedSeasonNeedsNoDates() {
        // given
        when(currentSeason.isFixed()).thenReturn(true);

        // when // then
        assertThat(refresher.refresh()).isEmpty();
        assertThat(asked).isEmpty();
    }

    private SampleMlbClient client(List<MlbSeason> seasons) {
        return new SampleMlbClient(SampleMlbClient.Data.empty().withSeasons(seasons)) {
            @Override
            public MlbSeason getSeason(int season) {
                asked.add(season);
                MlbSeason found = super.getSeason(season);
                if (blockYears.contains(season)) {
                    throw new MlbBlockedException("403", null);
                }
                if (failYears.contains(season)) {
                    throw new MlbApiException("502", null);
                }
                return found;
            }
        };
    }

    private static SeasonDates fetchedAt(int season, String instant) {
        SeasonDates dates = new SeasonDates(season);
        dates.update(LocalDate.of(season, 3, 25), LocalDate.of(season, 9, 27), null, Instant.parse(instant));
        return dates;
    }
}
