package com.korleaguer.ingest;

import com.korleaguer.domain.IngestLog;
import com.korleaguer.domain.IngestStatus;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

/**
 * 따라잡기(스케줄과 앱 시작 때의 수집)가 단계를 정해진 순서로 모두 돈다(이슈 #458).
 * 순서에는 까닭이 있다(IngestService.catchUp 설명). 시즌 날짜를 먼저 받아야 지금 시즌을 정하고,
 * 하이라이트 제목은 그 실행에서 받은 경기 상세까지 옮기고, 리그 평균은 앞 단계가 받은 경기 기록으로 받을 조합을 정한다.
 * MLB 안 위치·한국인 역대 기록·리그 평균은 실패해도 앞 일정 보기와 성적표 수집이 빠지지 않게 맨 뒤에 둔다.
 * 단계는 진짜 빈을 감싸 부른 차례만 본다. 경기 줄을 실제로 다시 쓰므로 공용 DB가 아니라 전용 H2를 쓴다.
 */
@SpringBootTest(properties =
        "spring.datasource.url=jdbc:h2:mem:catch-up-step-order-test;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1")
@ActiveProfiles("test")
class CatchUpStepOrderTest {

    @Autowired
    private IngestService ingestService;

    @MockitoSpyBean
    private SeasonDatesRefresher seasonDates;

    @MockitoSpyBean
    private PlayerRefresher playerRefresher;

    @MockitoSpyBean
    private GameIngest gameIngest;

    @MockitoSpyBean
    private GameDetailIngest gameDetails;

    @MockitoSpyBean
    private GameRecapIngest gameRecaps;

    @MockitoSpyBean
    private HighlightTitleIngest highlightTitles;

    @MockitoSpyBean
    private SeasonMetricRefresher seasonMetrics;

    @MockitoSpyBean
    private LeaguePositionRefresher leaguePositions;

    @MockitoSpyBean
    private KoreanRecordsRefresher koreanRecords;

    @MockitoSpyBean
    private TeamSeasonRefresher teamSeasons;

    @MockitoSpyBean
    private PastSeasonRefresher pastSeasons;

    @MockitoSpyBean
    private LeagueAverageRefresher leagueAverages;

    /** 앱이 뜰 때의 수집(경기 갱신과 앞 일정 보기 없음)이 남긴 호출은 지운다 */
    @BeforeEach
    void forgetStartupIngest() {
        clearInvocations(seasonDates, playerRefresher, gameIngest, gameDetails, gameRecaps, highlightTitles, seasonMetrics,
                leaguePositions, koreanRecords, teamSeasons, pastSeasons, leagueAverages);
    }

    @Test
    @DisplayName("경기 갱신과 앞 일정 보기를 켠 따라잡기는 열여섯 단계를 정해진 순서로 한 번씩 돈다")
    void catchUpRunsEveryStepInOrder() {
        // when
        IngestLog log = ingestService.catchUp(true, true);

        // then
        // 앞 단계가 예외를 던지면 남은 단계를 건너뛰므로, 순서보다 먼저 실행이 성공했는지 본다
        assertThat(log.getStatus()).as(log.getMessage()).isEqualTo(IngestStatus.SUCCESS);
        InOrder order = inOrder(seasonDates, playerRefresher, gameIngest, gameDetails, gameRecaps, highlightTitles, seasonMetrics,
                leaguePositions, koreanRecords, teamSeasons, pastSeasons, leagueAverages);
        order.verify(seasonDates).refresh();
        order.verify(playerRefresher).refresh(false);
        order.verify(gameIngest).backfillSeason(anyList(), anyInt());
        order.verify(gameIngest).refreshRecent();
        order.verify(gameIngest).recheckFinals();
        order.verify(gameIngest).fillLineups(anyInt());
        order.verify(gameDetails).fill(anyInt());
        order.verify(gameRecaps).fill(anyInt());
        order.verify(highlightTitles).translate(anyInt());
        order.verify(gameIngest).lookAhead();
        order.verify(seasonMetrics).refresh();
        order.verify(leaguePositions).refresh();
        order.verify(koreanRecords).refresh();
        order.verify(teamSeasons).refresh();
        order.verify(pastSeasons).refresh();
        order.verify(leagueAverages).refresh(anyBoolean());
    }

    @Test
    @DisplayName("경기 갱신과 앞 일정 보기를 끈 따라잡기는 그 네 단계만 빼고 같은 순서로 돈다")
    void plainCatchUpSkipsGamesAndLookAhead() {
        // when
        IngestLog log = ingestService.catchUp(false, false);

        // then
        assertThat(log.getStatus()).as(log.getMessage()).isEqualTo(IngestStatus.SUCCESS);
        InOrder order = inOrder(seasonDates, playerRefresher, gameIngest, gameDetails, gameRecaps, highlightTitles, seasonMetrics,
                leaguePositions, koreanRecords, teamSeasons, pastSeasons, leagueAverages);
        order.verify(seasonDates).refresh();
        order.verify(playerRefresher).refresh(false);
        order.verify(gameIngest).backfillSeason(anyList(), anyInt());
        order.verify(gameIngest).fillLineups(anyInt());
        order.verify(gameDetails).fill(anyInt());
        order.verify(gameRecaps).fill(anyInt());
        order.verify(highlightTitles).translate(anyInt());
        order.verify(leaguePositions).refresh();
        order.verify(koreanRecords).refresh();
        order.verify(teamSeasons).refresh();
        order.verify(pastSeasons).refresh();
        order.verify(leagueAverages).refresh(anyBoolean());
        verify(gameIngest, never()).refreshRecent();
        verify(gameIngest, never()).recheckFinals();
        verify(gameIngest, never()).lookAhead();
        verify(seasonMetrics, never()).refresh();
    }
}
