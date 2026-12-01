package com.korleaguer.api.screen;

import com.korleaguer.api.player.MoveEntry;
import com.korleaguer.api.player.MoveKind;
import com.korleaguer.api.player.MoveLabels;

import com.korleaguer.domain.Level;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

import static com.korleaguer.api.player.MoveKind.CALLED_UP;
import static com.korleaguer.api.player.MoveKind.DESIGNATED;
import static com.korleaguer.api.player.MoveKind.FREE_AGENT;
import static com.korleaguer.api.player.MoveKind.INJURED_LIST_ACTIVATED;
import static com.korleaguer.api.player.MoveKind.INJURED_LIST_PLACED;
import static com.korleaguer.api.player.MoveKind.INJURED_LIST_TRANSFERRED;
import static com.korleaguer.api.player.MoveKind.OPTIONED;
import static com.korleaguer.api.player.MoveKind.OUTRIGHTED;
import static com.korleaguer.api.player.MoveKind.REHAB_ASSIGNMENT;
import static com.korleaguer.api.player.MoveKind.RELEASED;
import static com.korleaguer.api.player.MoveKind.SIGNED_FREE_AGENT;
import static com.korleaguer.api.player.MoveKind.SUSPENDED;
import static com.korleaguer.api.player.MoveKind.TEAM_ASSIGNMENT;
import static com.korleaguer.api.player.MoveKind.TRADED;
import static com.korleaguer.api.player.MoveKind.UNLISTED;
import static com.korleaguer.api.screen.TimelineKind.INJURED;
import static com.korleaguer.api.screen.TimelineKind.MINORS;
import static com.korleaguer.api.screen.TimelineKind.MLB;
import static com.korleaguer.api.screen.TimelineKind.NO_TEAM;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

/**
 * 선수 이동 연표의 띠 구간(이슈 #203). 2026 시즌 우리 선수 여섯 명의 운영 이동 기록(선수 화면 moves, 2026-11-19)을
 * 그대로 옮긴 재료로, 띠가 사용자가 확인한 흐름과 같게 나오는지 본다. 첫 경기 날짜는 그 선수의 첫 메이저·마이너 경기다.
 */
class PlayerTimelinesTest {

    private static final LocalDate FROM = LocalDate.of(2026, 3, 1);
    private static final LocalDate TO = LocalDate.of(2026, 11, 19);

    @Test
    @DisplayName("이정후는 메이저 시즌 중에 두 번 다쳐 부상 구간이 둘이다")
    void leeJungHooIsInjuredTwiceAroundAMajorSeason() {
        // given
        List<PlayerTimelines.BandMove> moves = List.of(
                move("2026-05-22", "SC", INJURED_LIST_PLACED, "샌프란시스코", Level.MLB),
                move("2026-05-29", "SC", INJURED_LIST_ACTIVATED, "샌프란시스코", Level.MLB),
                move("2026-09-21", "SC", INJURED_LIST_PLACED, "샌프란시스코", Level.MLB),
                move("2026-09-29", "SC", INJURED_LIST_ACTIVATED, "샌프란시스코", Level.MLB));

        // when
        List<TimelineSegment> segments = PlayerTimelines.segments(moves, FROM, TO,
                firstGames("2026-03-26", "샌프란시스코", null, null));

        // then
        assertThat(spans(segments)).containsExactly(
                tuple(MLB, "2026-03-01", "2026-05-21"),
                tuple(INJURED, "2026-05-22", "2026-05-28"),
                tuple(MLB, "2026-05-29", "2026-09-20"),
                tuple(INJURED, "2026-09-21", "2026-09-28"),
                tuple(MLB, "2026-09-29", "2026-11-19"));
        assertThat(segments.getFirst().teamKo()).isEqualTo("샌프란시스코");
    }

    @Test
    @DisplayName("종류 코드가 빈 이동이 있어도 띠를 만들고 그 이동은 상태를 바꾸지 않는다")
    void aMoveWithoutTypeCodeDoesNotBreakTheBand() {
        // given
        List<PlayerTimelines.BandMove> moves = List.of(
                move("2026-04-10", null, UNLISTED, "샌프란시스코", Level.MLB),
                move("2026-05-22", "SC", INJURED_LIST_PLACED, "샌프란시스코", Level.MLB),
                move("2026-05-29", "SC", INJURED_LIST_ACTIVATED, "샌프란시스코", Level.MLB));

        // when
        List<TimelineSegment> segments = PlayerTimelines.segments(moves, FROM, TO,
                firstGames("2026-03-26", "샌프란시스코", null, null));

        // then
        assertThat(spans(segments)).containsExactly(
                tuple(MLB, "2026-03-01", "2026-05-21"),
                tuple(INJURED, "2026-05-22", "2026-05-28"),
                tuple(MLB, "2026-05-29", "2026-11-19"));
    }

    @Test
    @DisplayName("김혜성은 두 번 내려갔다 올라와 마이너와 메이저 구간이 번갈아 나온다")
    void kimHyeSeongGoesDownAndUpTwice() {
        // given
        List<PlayerTimelines.BandMove> moves = List.of(
                move("2026-03-22", "OPT", OPTIONED, "오클라호마시티", "트리플A", Level.MINORS),
                move("2026-04-05", "CU", CALLED_UP, "LA 다저스", Level.MLB),
                move("2026-05-29", "OPT", OPTIONED, "오클라호마시티", "트리플A", Level.MINORS),
                move("2026-09-28", "CU", CALLED_UP, "LA 다저스", Level.MLB));

        // when
        List<TimelineSegment> segments = PlayerTimelines.segments(moves, FROM, TO,
                firstGames("2026-04-05", "LA 다저스", "2026-03-27", "트리플A"));

        // then
        assertThat(spans(segments)).containsExactly(
                tuple(MINORS, "2026-03-01", "2026-04-04"),
                tuple(MLB, "2026-04-05", "2026-05-28"),
                tuple(MINORS, "2026-05-29", "2026-09-27"),
                tuple(MLB, "2026-09-28", "2026-11-19"));
        // 마이너 구간은 이동 기록의 도착 팀 이름과 단계를 따로 쓴다
        assertThat(segments.getFirst()).extracting(TimelineSegment::teamKo, TimelineSegment::levelKo)
                .containsExactly("오클라호마시티", "트리플A");
        assertThat(segments.get(1)).extracting(TimelineSegment::teamKo, TimelineSegment::levelKo).containsExactly("LA 다저스", null);
    }

    @Test
    @DisplayName("김하성은 재활 경기를 뛰어도 해제 전날까지 부상 구간이다")
    void kimHaSeongStartsInjuredAndRehabAssignmentsKeepTheInjury() {
        // given
        List<PlayerTimelines.BandMove> moves = List.of(
                move("2025-12-15", "SFA", SIGNED_FREE_AGENT, "애틀랜타", Level.MLB), // 기간 밖
                move("2026-03-25", "SC", INJURED_LIST_PLACED, "애틀랜타", Level.MLB),
                move("2026-04-28", "ASG", REHAB_ASSIGNMENT, "콜럼버스", "더블A", Level.MINORS),
                move("2026-05-05", "ASG", REHAB_ASSIGNMENT, "귀넷", "트리플A", Level.MINORS),
                move("2026-05-11", "SC", INJURED_LIST_ACTIVATED, "애틀랜타", Level.MLB),
                move("2026-07-04", "SC", INJURED_LIST_PLACED, "애틀랜타", Level.MLB),
                move("2026-07-13", "ASG", REHAB_ASSIGNMENT, "FCL 브레이브스", "루키", Level.MINORS),
                move("2026-07-17", "ASG", REHAB_ASSIGNMENT, "귀넷", "트리플A", Level.MINORS),
                move("2026-08-03", "SC", INJURED_LIST_ACTIVATED, "애틀랜타", Level.MLB),
                move("2026-10-29", "DFA", FREE_AGENT, "애틀랜타", Level.MLB));

        // when
        List<TimelineSegment> segments = PlayerTimelines.segments(moves, FROM, TO,
                firstGames("2026-03-26", "애틀랜타", "2026-04-29", "더블A"));

        // then
        // 재활 경기(마이너)를 뛰어도 부상 구간이고, 구간 끝은 해제일 전날이다
        assertThat(spans(segments)).containsExactly(
                tuple(INJURED, "2026-03-01", "2026-05-10"),
                tuple(MLB, "2026-05-11", "2026-07-03"),
                tuple(INJURED, "2026-07-04", "2026-08-02"),
                tuple(MLB, "2026-08-03", "2026-10-28"),
                tuple(NO_TEAM, "2026-10-29", "2026-11-19"));
        assertThat(segments.getLast()).extracting(TimelineSegment::teamKo, TimelineSegment::levelKo).containsExactly(null, null);
    }

    @Test
    @DisplayName("송성문은 부상자 명단에서 해제된 날 바로 마이너 구간으로 넘어간다")
    void songSeongMunLeavesTheInjuredListStraightIntoTheMinors() {
        // given
        List<PlayerTimelines.BandMove> moves = List.of(
                move("2025-12-22", "SFA", SIGNED_FREE_AGENT, "샌디에이고", Level.MLB),
                move("2026-03-25", "SC", INJURED_LIST_PLACED, "샌디에이고", Level.MLB),
                move("2026-03-27", "ASG", REHAB_ASSIGNMENT, "엘패소", "트리플A", Level.MINORS),
                // 같은 날 강등이 해제보다 먼저 적혀 있어도 해제를 먼저 본다
                move("2026-04-16", "OPT", OPTIONED, "엘패소", "트리플A", Level.MINORS),
                move("2026-04-16", "SC", INJURED_LIST_ACTIVATED, "샌디에이고", Level.MLB),
                move("2026-04-25", "CU", CALLED_UP, "샌디에이고", Level.MLB),
                move("2026-04-27", "OPT", OPTIONED, "엘패소", "트리플A", Level.MINORS),
                move("2026-05-05", "CU", CALLED_UP, "샌디에이고", Level.MLB),
                move("2026-08-24", "OPT", OPTIONED, "엘패소", "트리플A", Level.MINORS),
                move("2026-08-30", "CU", CALLED_UP, "샌디에이고", Level.MLB));

        // when
        List<TimelineSegment> segments = PlayerTimelines.segments(moves, FROM, TO,
                firstGames("2026-04-25", "샌디에이고", "2026-03-27", "트리플A"));

        // then
        assertThat(spans(segments)).containsExactly(
                tuple(INJURED, "2026-03-01", "2026-04-15"),
                tuple(MINORS, "2026-04-16", "2026-04-24"),
                tuple(MLB, "2026-04-25", "2026-04-26"),
                tuple(MINORS, "2026-04-27", "2026-05-04"),
                tuple(MLB, "2026-05-05", "2026-08-23"),
                tuple(MINORS, "2026-08-24", "2026-08-29"),
                tuple(MLB, "2026-08-30", "2026-11-19"));
    }

    @Test
    @DisplayName("고우석은 마이너 팀을 옮겨도 한 구간이고 FA 선언 뒤 팀이 없다")
    void goWooSeokMergesMinorStopsAndEndsWithoutATeam() {
        // given
        List<PlayerTimelines.BandMove> moves = List.of(
                move("2026-04-08", "ASG", TEAM_ASSIGNMENT, "이리", "더블A", Level.MINORS),
                move("2026-05-08", "ASG", TEAM_ASSIGNMENT, "톨레도", "트리플A", Level.MINORS),
                move("2026-07-05", "TR", TRADED, "미네소타", Level.MLB), // 상태는 그대로
                move("2026-07-06", "ASG", TEAM_ASSIGNMENT, "세인트폴", "트리플A", Level.MINORS),
                move("2026-07-07", "SE", CALLED_UP, "미네소타", Level.MLB),
                move("2026-07-21", "OPT", OPTIONED, "세인트폴", "트리플A", Level.MINORS),
                move("2026-07-25", "SU", SUSPENDED, "세인트폴", "트리플A", Level.MINORS),
                move("2026-08-28", "DES", DESIGNATED, "미네소타", Level.MLB),
                move("2026-08-30", "DFA", FREE_AGENT, "세인트폴", "트리플A", Level.MINORS),
                move("2026-08-30", "OUT", OUTRIGHTED, "세인트폴", "트리플A", Level.MINORS));

        // when
        List<TimelineSegment> segments = PlayerTimelines.segments(moves, FROM, TO,
                firstGames("2026-07-07", "미네소타", "2026-03-29", "트리플A"));

        // then
        // 마이너 안에서 팀·단계가 바뀌어도 한 구간이다. 같은 날 방출·FA 선언이 이관보다 나중이라 팀 없음이 이긴다
        assertThat(spans(segments)).containsExactly(
                tuple(MINORS, "2026-03-01", "2026-07-06"),
                tuple(MLB, "2026-07-07", "2026-07-20"),
                tuple(MINORS, "2026-07-21", "2026-08-29"),
                tuple(NO_TEAM, "2026-08-30", "2026-11-19"));
        // 합친 구간의 팀·단계는 가장 오래 머문 곳(5/8부터 톨레도)
        assertThat(segments.getFirst()).extracting(TimelineSegment::teamKo, TimelineSegment::levelKo)
                .containsExactly("톨레도", "트리플A");
    }

    @Test
    @DisplayName("배지환은 방출 뒤 메이저에 갔다가 마이너로 내려가 다치고 FA가 된다")
    void baeJiHwanReturnsAfterBeingReleasedAndEndsInjuredThenFreeAgent() {
        // given
        List<PlayerTimelines.BandMove> moves = List.of(
                move("2026-01-08", "OUT", OUTRIGHTED, "시러큐스", "트리플A", Level.MINORS), // 기간 밖
                move("2026-08-04", "REL", RELEASED, "시러큐스", "트리플A", Level.MINORS),
                move("2026-08-09", "SFA", SIGNED_FREE_AGENT, "밀워키", Level.MLB),
                move("2026-08-09", "SE", CALLED_UP, "밀워키", Level.MLB),
                move("2026-08-15", "DES", DESIGNATED, "밀워키", Level.MLB),
                move("2026-08-19", "OUT", OUTRIGHTED, "내슈빌", "트리플A", Level.MINORS),
                move("2026-08-25", "SC", INJURED_LIST_PLACED, "내슈빌", "트리플A", Level.MINORS),
                move("2026-09-01", "SC", INJURED_LIST_TRANSFERRED, "내슈빌", "트리플A", Level.MINORS),
                move("2026-11-02", "DFA", FREE_AGENT, "내슈빌", "트리플A", Level.MINORS));

        // when
        List<TimelineSegment> segments = PlayerTimelines.segments(moves, FROM, TO,
                firstGames("2026-08-09", "밀워키", "2026-03-28", "트리플A"));

        // then
        assertThat(spans(segments)).containsExactly(
                tuple(MINORS, "2026-03-01", "2026-08-03"),
                tuple(NO_TEAM, "2026-08-04", "2026-08-08"),
                tuple(MLB, "2026-08-09", "2026-08-18"),
                tuple(MINORS, "2026-08-19", "2026-08-24"),
                tuple(INJURED, "2026-08-25", "2026-11-01"),
                tuple(NO_TEAM, "2026-11-02", "2026-11-19"));
        // 마이너에서 다친 구간은 있던 팀·단계를 그대로 보인다
        assertThat(segments.get(4)).extracting(TimelineSegment::teamKo, TimelineSegment::levelKo)
                .containsExactly("내슈빌", "트리플A");
    }

    @Test
    @DisplayName("띠 구간은 시작부터 끝까지 빈 날 없이 이어진다")
    void segmentsCoverTheWholeBandWithoutGaps() {
        // given
        List<PlayerTimelines.BandMove> moves = List.of(
                move("2026-05-22", "SC", INJURED_LIST_PLACED, "샌프란시스코", Level.MLB),
                move("2026-05-29", "SC", INJURED_LIST_ACTIVATED, "샌프란시스코", Level.MLB));

        // when
        List<TimelineSegment> segments = PlayerTimelines.segments(moves, FROM, TO,
                firstGames("2026-03-26", "샌프란시스코", null, null));

        // then
        assertThat(segments.getFirst().from()).isEqualTo(FROM);
        assertThat(segments.getLast().to()).isEqualTo(TO);
        for (int i = 1; i < segments.size(); i++) {
            assertThat(segments.get(i).from()).isEqualTo(segments.get(i - 1).to().plusDays(1));
            assertThat(segments.get(i).kind()).isNotEqualTo(segments.get(i - 1).kind());
        }
    }

    @Test
    @DisplayName("경기도 상태를 바꾸는 이동도 없거나 끝 날이 시작보다 앞서면 구간이 없다")
    void noRecordsOrAnEmptyBandGiveNoSegments() {
        // when // then
        // 그 시즌 경기도 상태를 바꾸는 이동도 없다(없는 시즌)
        assertThat(PlayerTimelines.segments(List.of(), FROM, TO, PlayerTimelines.FirstGames.NONE)).isEmpty();
        assertThat(PlayerTimelines.segments(List.of(move("2026-08-05", "TR", TRADED, "미네소타", Level.MLB)), FROM, TO,
                PlayerTimelines.FirstGames.NONE)).isEmpty();
        // 시즌이 아직 오지 않아 띠 끝이 시작보다 앞선다
        assertThat(PlayerTimelines.segments(List.of(), TO, FROM, firstGames("2026-03-26", "샌프란시스코", null, null)))
                .isEmpty();
    }

    @Test
    @DisplayName("첫 경기가 첫 이동보다 먼저면 그 경기로, 아니면 이동으로 시작 상태를 정한다")
    void aGameBeforeTheFirstMoveSetsTheStartingStateOtherwiseTheMoveDoes() {
        // given
        // 마이너 경기가 첫 이동(콜업)보다 먼저면 마이너에서 시작, 첫 이동이 먼저면 그 이동 직전 상태를 거슬러 둔다
        List<PlayerTimelines.BandMove> upMove = List.of(move("2026-06-10", "CU", CALLED_UP, "시애틀", Level.MLB));

        // when // then
        assertThat(spans(PlayerTimelines.segments(upMove, FROM, TO, firstGames(null, null, "2026-04-01", "더블A"))))
                .containsExactly(tuple(MINORS, "2026-03-01", "2026-06-09"), tuple(MLB, "2026-06-10", "2026-11-19"));
        assertThat(spans(PlayerTimelines.segments(upMove, FROM, TO, firstGames(null, null, "2026-07-01", "더블A"))))
                .containsExactly(tuple(MLB, "2026-03-01", "2026-11-19"));
    }

    /** MLB 구단이나 단계를 모르는 팀으로 옮긴 이동 */
    private static PlayerTimelines.BandMove move(String date, String typeCode, MoveKind kind, String toTeam,
                                                 Level toLevel) {
        return move(date, typeCode, kind, toTeam, null, toLevel);
    }

    /**
     * 마이너 팀으로 옮긴 이동. 이동 목록에 보이는 팀 이름은 운영처럼 "오클라호마시티(트리플A)"다. 띠는 이동 목록에 보이는
     * 이름(labelKo)을 읽지 않으므로 종류 이름을 그대로 넣는다
     */
    private static PlayerTimelines.BandMove move(String date, String typeCode, MoveKind kind, String toTeam,
                                                 String toLevelKo, Level toLevel) {
        String shown = toTeam == null || toLevelKo == null ? toTeam : toTeam + "(" + toLevelKo + ")";
        return new PlayerTimelines.BandMove(
                new MoveEntry(LocalDate.parse(date), typeCode, kind.name(), null, shown, toLevel), kind, toTeam,
                toLevelKo);
    }

    @Test
    @DisplayName("이동 목록에 보이는 이름을 다른 말로 바꿔도 부상·재활·복귀 구간은 그대로다")
    void bandIgnoresTheShownMoveName() {
        // given
        // 운영 이름("부상자 명단 등재" 등)으로 만든 띠와, 같은 이동의 이름만 "IL 등재"처럼 바꾼 띠를 비교한다
        String[][] rows = {
                {"2026-05-22", "SC", "Status Change", "San Diego Padres placed RHP Somebody on the 15-day injured list.",
                        "IL 등재"},
                {"2026-06-10", "SC", "Status Change",
                        "San Diego Padres transferred RHP Somebody from the 15-day injured list to the 60-day injured list.",
                        "IL 옮김"},
                {"2026-07-01", "ASG", "Assigned",
                        "San Diego Padres sent RHP Somebody on a rehab assignment to El Paso Chihuahuas.", "재활 등판"},
                {"2026-07-15", "SC", "Status Change", "San Diego Padres activated RHP Somebody from the 60-day injured list.",
                        "IL 복귀"},
                {"2026-08-01", "OPT", "Optioned", "San Diego Padres optioned RHP Somebody to El Paso Chihuahuas.",
                        "마이너로"},
                {"2026-08-20", "CU", "Recalled", "San Diego Padres recalled RHP Somebody from El Paso Chihuahuas.",
                        "메이저로"},
                {"2026-10-01", "DFA", "Declared Free Agency", "RHP Somebody elected free agency.", "FA"}};
        List<PlayerTimelines.BandMove> shownAsIs = new ArrayList<>();
        List<PlayerTimelines.BandMove> renamed = new ArrayList<>();
        for (String[] row : rows) {
            MoveKind kind = MoveLabels.kind(row[1], row[2], row[3]);
            shownAsIs.add(bandMove(row[0], row[1], MoveLabels.korean(row[1], row[2], row[3]), kind));
            renamed.add(bandMove(row[0], row[1], row[4], kind));
        }
        PlayerTimelines.FirstGames first = firstGames("2026-03-26", "샌디에이고", null, null);

        // when
        List<TimelineSegment> asIs = PlayerTimelines.segments(shownAsIs, FROM, TO, first);
        List<TimelineSegment> afterRename = PlayerTimelines.segments(renamed, FROM, TO, first);

        // then
        assertThat(spans(asIs)).containsExactly(
                tuple(MLB, "2026-03-01", "2026-05-21"),
                tuple(INJURED, "2026-05-22", "2026-07-14"),
                tuple(MLB, "2026-07-15", "2026-07-31"),
                tuple(MINORS, "2026-08-01", "2026-08-19"),
                tuple(MLB, "2026-08-20", "2026-09-30"),
                tuple(NO_TEAM, "2026-10-01", "2026-11-19"));
        assertThat(afterRename).isEqualTo(asIs);
    }

    private static PlayerTimelines.BandMove bandMove(String date, String typeCode, String label, MoveKind kind) {
        return new PlayerTimelines.BandMove(
                new MoveEntry(LocalDate.parse(date), typeCode, label, null, null, null), kind, null, null);
    }

    @Test
    @DisplayName("이동 목록에 보이는 팀 이름의 모양이 달라도 마이너 구간의 팀과 단계는 따로 받은 값 그대로다")
    void minorBandUsesTheArrivedTeamNotTheShownLabel() {
        // given
        // 이동 목록의 표시를 "트리플A 오클라호마시티"처럼 바꿔도 띠는 따로 받은 팀(오클라호마시티)과 단계(트리플A)를 쓴다
        List<PlayerTimelines.BandMove> moves = List.of(new PlayerTimelines.BandMove(
                new MoveEntry(LocalDate.parse("2026-05-29"), "OPT", "마이너 강등(옵션)", null, "트리플A 오클라호마시티",
                        Level.MINORS),
                OPTIONED, "오클라호마시티", "트리플A"));

        // when
        List<TimelineSegment> segments = PlayerTimelines.segments(moves, FROM, TO,
                firstGames("2026-04-05", "LA 다저스", null, null));

        // then
        assertThat(segments.getLast()).extracting(TimelineSegment::kind, TimelineSegment::teamKo, TimelineSegment::levelKo)
                .containsExactly(MINORS, "오클라호마시티", "트리플A");
    }

    @Test
    @DisplayName("메이저로 옮기는 이동의 도착 팀이 마이너 팀이어도 메이저 구간의 팀 이름에는 단계를 붙이지 않는다")
    void majorBandDropsTheMinorLevelOfTheArrivedTeam() {
        // given
        // 정상 기록에서는 나오지 않는 모양: 콜업인데 도착 팀이 귀넷(트리플A). 예전에는 팀 칸에 "귀넷(트리플A)"가 그대로 들어갔다
        List<PlayerTimelines.BandMove> moves = List.of(
                move("2026-06-10", "CU", CALLED_UP, "귀넷", "트리플A", Level.MLB));

        // when
        List<TimelineSegment> segments = PlayerTimelines.segments(moves, FROM, TO,
                firstGames(null, null, "2026-04-01", "트리플A"));

        // then
        assertThat(segments.getLast()).extracting(TimelineSegment::kind, TimelineSegment::teamKo, TimelineSegment::levelKo)
                .containsExactly(MLB, "귀넷", null);
    }

    private static PlayerTimelines.FirstGames firstGames(String majorDay, String majorTeam, String minorDay,
                                                         String minorLevel) {
        return new PlayerTimelines.FirstGames(majorDay == null ? null : LocalDate.parse(majorDay), majorTeam,
                minorDay == null ? null : LocalDate.parse(minorDay), minorLevel);
    }

    private static List<org.assertj.core.groups.Tuple> spans(List<TimelineSegment> segments) {
        return segments.stream().map(s -> tuple(s.kind(), s.from().toString(), s.to().toString())).toList();
    }
}
