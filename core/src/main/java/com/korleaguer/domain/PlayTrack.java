package com.korleaguer.domain;

import io.swagger.v3.oas.annotations.media.Schema;
import org.jspecify.annotations.Nullable;

import java.util.List;

/**
 * 타석 하나에 들어온 공 전부와 그 타석의 상황. 웹 '타석 다시 보기'가 공 궤적과 타구를 그릴 때 쓴다(이슈 #598).
 * 수집(ingest)이 MLB 타석별 기록에서 만들어 player_game_track.payload에 '타석 마지막 공 번호 → 이 모양' JSON으로 저장하고,
 * 화면용 API가 경기 상세 응답의 타석(GameDetail.GamePlay.track)에 붙여 준다.
 * 필드 이름이 곧 저장된 JSON이자 웹과의 약속이다(이름·모양을 바꾸면 이미 저장된 줄을 못 읽는다).
 *
 * @param batSide         타자가 그 타석에 선 쪽. 모르면 null
 * @param pitchHand       투수가 던지는 손. 모르면 null
 * @param onFirst         타석을 시작할 때 1루에 주자가 있었는지(2루·3루도 같다)
 * @param outsBefore      타석을 시작할 때 아웃 수
 * @param outsAfter       타석이 끝난 뒤 아웃 수(3이면 이닝이 끝났다)
 * @param awayScoreBefore 타석을 시작할 때 원정 팀 점수
 * @param awayScoreAfter  타석이 끝난 뒤 원정 팀 점수
 * @param runnersAfter    타석이 끝난 뒤 주자(이슈 #606). 이닝이 끝났으면 모두 비어 있다.
 *                        이 필드가 생기기 전에 저장한 줄이면 null이고, 그때 웹은 타석 뒤 주자를 알 수 없다고 본다
 * @param hitSpot         타구가 떨어지거나 잡힌 곳. 공을 치지 않았거나 MLB가 주지 않았으면 null
 * @param pitches         들어온 공 순서대로(견제·주루 동작은 뺀다). 하나 이상
 */
public record PlayTrack(
        @Schema(allowableValues = {"L", "R"}) @Nullable String batSide,
        @Schema(allowableValues = {"L", "R"}) @Nullable String pitchHand,
        boolean onFirst,
        boolean onSecond,
        boolean onThird,
        int outsBefore,
        int outsAfter,
        int awayScoreBefore,
        int homeScoreBefore,
        int awayScoreAfter,
        int homeScoreAfter,
        @Nullable Runners runnersAfter,
        @Nullable HitSpot hitSpot,
        List<Pitch> pitches) {

    public static final String BALL = "BALL";
    public static final String CALLED_STRIKE = "CALLED_STRIKE";
    public static final String SWINGING_STRIKE = "SWINGING_STRIKE";
    public static final String FOUL = "FOUL";
    public static final String IN_PLAY = "IN_PLAY";
    public static final String HIT_BY_PITCH = "HIT_BY_PITCH";

    /**
     * 공 하나.
     *
     * @param call     판정 종류. 웹이 색과 타자 동작(휘두름·지켜봄)을 고를 때 쓴다
     * @param callKo   한국어 판정("볼", "스트라이크", "헛스윙", "파울", "타격" …)
     * @param pitchKo  구종("직구", "슬라이더" …). 모르면 null
     * @param pitchKmh 구속(km/h). 모르면 null
     * @param balls    이 공까지 센 볼 수
     * @param strikes  이 공까지 센 스트라이크 수
     * @param flight   궤적. 추적 장비가 없는 구장이거나 값이 하나라도 빠졌으면 null
     */
    public record Pitch(
            @Schema(allowableValues = {BALL, CALLED_STRIKE, SWINGING_STRIKE, FOUL, IN_PLAY, HIT_BY_PITCH}) String call,
            String callKo,
            @Nullable String pitchKo,
            @Nullable Integer pitchKmh,
            int balls,
            int strikes,
            @Nullable Flight flight) {
    }

    /**
     * 공 궤적. MLB가 주는 값 그대로다(단위 피트·초). 웹이 화면 좌표로 바꾼다.
     * 홈플레이트 뒤 끝이 원점이고 x는 포수가 볼 때 오른쪽, y는 투수 쪽, z는 위다.
     * t초 뒤 위치는 x0 + vx0·t + ax·t²/2 이고(y·z도 같다), t = 0은 공이 (x0, y0, z0)을 지날 때다(y0은 홈플레이트 50피트 앞).
     *
     * @param plateTime  공을 놓은 뒤 홈플레이트까지 걸린 시간(초)
     * @param extension  투수판(홈플레이트에서 60.5피트)에서 공을 놓은 곳까지 앞으로 나온 거리(피트). 모르면 null
     * @param zoneTop    그 타자의 스트라이크존 윗선 높이(피트)
     * @param zoneBottom 스트라이크존 아랫선 높이(피트)
     */
    public record Flight(
            double x0,
            double y0,
            double z0,
            double vx0,
            double vy0,
            double vz0,
            double ax,
            double ay,
            double az,
            double plateTime,
            @Nullable Double extension,
            double zoneTop,
            double zoneBottom) {
    }

    /**
     * 루마다 주자가 있는지.
     */
    public record Runners(boolean first, boolean second, boolean third) {
    }

    /**
     * 구장 위의 한 점(피트). 홈플레이트가 원점이고 x는 포수가 볼 때 오른쪽(1루 쪽), y는 중견수 쪽이다.
     */
    public record HitSpot(double x, double y) {
    }
}
