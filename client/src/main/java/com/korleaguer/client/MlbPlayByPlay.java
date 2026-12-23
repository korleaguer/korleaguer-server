package com.korleaguer.client;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.util.List;

/**
 * 경기 타석별 기록(/api/v1/game/{gamePk}/playByPlay)에서 쓰는 칸만. 마이너 경기도 같은 모양으로 온다.
 * allPlays는 타석(또는 타석을 끝낸 주루 플레이)마다 한 줄이고, playEvents는 그 타석의 공·주루 동작이다.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record MlbPlayByPlay(List<Play> allPlays) {

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Play(Result result, About about, Count count, Matchup matchup, List<Event> playEvents,
                       List<Runner> runners) {
    }

    /**
     * @param eventType 결과 종류(single, home_run, field_out, strikeout …)
     * @param description 영어 설명("Jung Hoo Lee homers (10) on a fly ball to right field.")
     * @param awayScore 이 타석이 끝난 뒤 원정 팀 점수
     * @param homeScore 이 타석이 끝난 뒤 홈 팀 점수
     */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Result(String event, String eventType, String description, Integer rbi, Integer awayScore,
                         Integer homeScore) {
    }

    /** @param halfInning top(초) / bottom(말) */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record About(Integer atBatIndex, String halfInning, Integer inning, Boolean isComplete) {
    }

    /** 타석이 끝났을 때의 볼카운트와 아웃 */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Count(Integer balls, Integer strikes, Integer outs) {
    }

    /**
     * @param batSide 이 타석에서 타자가 선 쪽(L·R. 스위치 타자도 그 타석에 선 쪽이 온다)
     * @param pitchHand 투수가 던지는 손(L·R)
     * @param postOnFirst 이 타석이 끝난 뒤 1루 주자. 없으면 null(2루·3루도 같다)
     */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Matchup(Person batter, Person pitcher, Side batSide, Side pitchHand, Person postOnFirst,
                          Person postOnSecond, Person postOnThird) {
    }

    /** @param code L(왼쪽) · R(오른쪽) */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Side(String code) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Person(Long id, String fullName) {
    }

    /**
     * 공 하나(isPitch) 또는 주루 동작. playId는 공마다 붙는 번호(Baseball Savant 영상 주소에 쓴다).
     *
     * @param count 이 공까지 센 볼카운트
     */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Event(Boolean isPitch, String playId, Details details, Count count, PitchData pitchData,
                        HitData hitData) {
    }

    /**
     * @param code 공 결과 코드(B 볼, C 루킹 스트라이크, S 헛스윙, F 파울, T 파울팁, X 인플레이, D 인플레이 안타, E 인플레이 득점 …)
     * @param type 구종(code: FF·SL·CU …, description: "Four-Seam Fastball")
     * @param isInPlay 친 공이 인플레이가 됐는지
     * @param isStrike 스트라이크로 센 공인지(헛스윙·파울 포함)
     * @param eventType 공이 아닌 동작의 종류(runner_placed 연장 이닝을 2루 주자와 함께 시작, pitching_substitution 투수 교체 …).
     *                  공에는 없다
     */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Details(String code, String description, PitchType type, Boolean isInPlay, Boolean isStrike,
                          String eventType) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record PitchType(String code, String description) {
    }

    /**
     * @param startSpeed 구속(mph)
     * @param strikeZoneTop 그 타자의 스트라이크존 윗선 높이(피트)
     * @param strikeZoneBottom 스트라이크존 아랫선 높이(피트)
     * @param plateTime 공이 홈플레이트까지 가는 데 걸린 시간(초)
     * @param extension 투수판에서 공을 놓은 곳까지 앞으로 나온 거리(피트)
     */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record PitchData(Double startSpeed, Double strikeZoneTop, Double strikeZoneBottom,
                            PitchCoordinates coordinates, Double plateTime, Double extension) {
    }

    /**
     * 공 궤적(추적 장비가 있는 구장만 온다). 홈플레이트 뒤 끝이 원점이고 단위는 피트·초다.
     * x는 포수가 볼 때 오른쪽, y는 투수 쪽, z는 위. (x0, y0, z0)은 홈플레이트 50피트 앞(y0 = 50)을 지날 때의 위치,
     * (vX0, vY0, vZ0)은 그때 속도, (aX, aY, aZ)는 가속도(일정하다고 본다)
     */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record PitchCoordinates(Double x0, Double y0, Double z0, Double vX0, Double vY0, Double vZ0, Double aX,
                                   Double aY, Double aZ) {
    }

    /**
     * @param launchSpeed 타구 속도(mph)
     * @param launchAngle 발사각(도)
     * @param totalDistance 비거리(피트)
     * @param trajectory ground_ball · fly_ball · line_drive · popup · bunt_grounder …
     * @param location 타구가 간 수비 위치 번호(1 투수 ~ 9 우익수)
     * @param coordinates 타구가 떨어지거나 잡힌 곳(MLB 구장 그림의 점)
     */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record HitData(Double launchSpeed, Double launchAngle, Double totalDistance, String trajectory,
                          String location, HitCoordinates coordinates) {
    }

    /** MLB 구장 그림(250×250) 위의 점. 홈플레이트가 (125.42, 198.27)이고 한 칸이 2.5피트다 */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record HitCoordinates(Double coordX, Double coordY) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Runner(RunnerDetails details, List<Credit> credits) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record RunnerDetails(Person runner) {
    }

    /** 수비 기록(누가 공을 잡았나). credit: f_putout · f_assist · f_fielded_ball · f_fielding_error … */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Credit(Position position, String credit) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Position(String abbreviation) {
    }
}
