package com.korleaguer.ingest;

import com.korleaguer.client.MlbScheduleGame;
import com.korleaguer.client.MlbTeam;
import com.korleaguer.domain.Game;
import com.korleaguer.domain.GameRepository;
import com.korleaguer.support.CommittedDbTest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.time.Instant;
import java.util.List;

import static com.korleaguer.client.MlbFixtures.team;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * 일정 저장(GameWriter.saveGames)이 MLB의 시각 미정 경기를 어떻게 두는지(이슈 #586). 저장한 뒤 DB에서 다시 읽어 본다.
 * 함께 쓰는 DB에는 샘플 수집이 남긴 경기가 있어, 표를 통째로 비우지 않고 이 클래스가 쓰는 시험 경기 줄만 지운다.
 */
@CommittedDbTest
class GameWriterTimeTbdTest {

    private static final long GAME_PK = 990586L;
    private static final MlbTeam ATL = team(144, "Atlanta Braves");
    private static final MlbTeam LAD = team(119, "Los Angeles Dodgers");
    private static final Instant NOW = Instant.parse("2026-12-16T00:00:00Z");

    @Autowired
    private GameWriter writer;

    @Autowired
    private GameRepository games;

    @BeforeEach
    void setUp() {
        games.deleteById(GAME_PK);
    }

    @AfterEach
    void tearDown() {
        games.deleteById(GAME_PK);
    }

    @Test
    @DisplayName("시각 미정인 경기 전 경기는 임시 시각 대신 공식 날짜 다음 날 한국 8시로 저장하고 시각 미정으로 적는다")
    void scheduledTbdGameIsStoredAtAssumedKoreanMorning() {
        // given
        // 미국 3월 25일 경기, 임시 시각 10:33Z(한국 3월 25일 19:33)
        MlbScheduleGame tbd = game("2027-03-25T10:33:00Z", "2027-03-25", "Preview", "S", "Scheduled", true);

        // when
        writer.saveGames(List.of(tbd), NOW);

        // then
        Game saved = games.findById(GAME_PK).orElseThrow();
        assertThat(saved.isStartTimeTbd()).isTrue();
        // 한국 3월 26일 08:00
        assertThat(saved.getStartTimeUtc()).isEqualTo(Instant.parse("2027-03-25T23:00:00Z"));
    }

    @Test
    @DisplayName("시각 미정 경기가 경기 전에 지연돼도 어림한 시각과 시각 미정을 그대로 둔다")
    void delayedStartTbdGameKeepsAssumedTime() {
        // given
        MlbScheduleGame delayed = game("2027-03-25T10:33:00Z", "2027-03-25", "Preview", "P", "Delayed Start: Rain",
                true);

        // when
        writer.saveGames(List.of(delayed), NOW);

        // then
        Game saved = games.findById(GAME_PK).orElseThrow();
        assertThat(saved.isStartTimeTbd()).isTrue();
        assertThat(saved.getStartTimeUtc()).isEqualTo(Instant.parse("2027-03-25T23:00:00Z"));
    }

    @Test
    @DisplayName("시각이 정해지기 전에 취소된 경기도 어림한 시각으로 두어 날짜가 하루 이르지 않고, 시각 미정 표시는 달지 않는다")
    void canceledTbdGameKeepsAssumedTime() {
        // given
        // 2022 직장폐쇄 때처럼 시각을 정하기 전에 취소된 경기
        MlbScheduleGame canceled = game("2027-03-25T10:33:00Z", "2027-03-25", "Final", "C", "Cancelled", true);

        // when
        writer.saveGames(List.of(canceled), NOW);

        // then
        // 화면은 '취소'로 그리므로 시각 미정 표시는 달지 않는다
        Game saved = games.findById(GAME_PK).orElseThrow();
        assertThat(saved.isStartTimeTbd()).isFalse();
        assertThat(saved.getStartTimeUtc()).isEqualTo(Instant.parse("2027-03-25T23:00:00Z"));
    }

    @Test
    @DisplayName("MLB가 시각을 정하면 다음 수집 때 실제 시각으로 덮고 시각 미정을 뗀다")
    void decidedTimeReplacesAssumedTime() {
        // given
        writer.saveGames(List.of(game("2027-03-25T10:33:00Z", "2027-03-25", "Preview", "S", "Scheduled", true)),
                NOW);

        // when
        writer.saveGames(List.of(game("2027-03-26T02:10:00Z", "2027-03-25", "Preview", "S", "Scheduled", false)),
                NOW);

        // then
        Game saved = games.findById(GAME_PK).orElseThrow();
        assertThat(saved.isStartTimeTbd()).isFalse();
        assertThat(saved.getStartTimeUtc()).isEqualTo(Instant.parse("2027-03-26T02:10:00Z"));
    }

    @Test
    @DisplayName("끝난 경기는 시각 미정 표시가 남아 있어도 MLB가 준 시각을 실제 시각으로 저장한다")
    void finishedGameKeepsMlbTimeEvenIfFlagged() {
        // given
        // 2026 정규시즌에 이런 경기가 4개 있었다(예: 2026-04-05 컵스-가디언스, 17:15Z)
        MlbScheduleGame finished = game("2026-04-05T17:15:00Z", "2026-04-05", "Final", "F", "Final", true);

        // when
        writer.saveGames(List.of(finished), NOW);

        // then
        Game saved = games.findById(GAME_PK).orElseThrow();
        assertThat(saved.isStartTimeTbd()).isFalse();
        assertThat(saved.getStartTimeUtc()).isEqualTo(Instant.parse("2026-04-05T17:15:00Z"));
    }

    private static MlbScheduleGame game(String gameDate, String officialDate, String abstractState, String codedState,
                                        String detailedState, boolean startTimeTbd) {
        boolean finished = "Final".equals(abstractState);
        return new MlbScheduleGame(GAME_PK, "R", gameDate.substring(0, 4), gameDate, officialDate,
                new MlbScheduleGame.Status(abstractState, codedState, detailedState, startTimeTbd),
                new MlbScheduleGame.Teams(new MlbScheduleGame.Side(ATL, finished ? 2 : null),
                        new MlbScheduleGame.Side(LAD, finished ? 4 : null)),
                new MlbScheduleGame.Venue("Dodger Stadium"), "N", 1);
    }
}
