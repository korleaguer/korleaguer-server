package com.korleaguer.api.season;

import com.korleaguer.domain.Pitching;

/**
 * 테스트용 투구 기록. 숫자 11개를 늘어놓지 않고 쓰는 칸의 이름만 적는다: {@code PitchingLine.outs(18).earnedRuns(2).build()}.
 * 적지 않은 칸은 0이다. {@link BattingLine}과 같은 모양이고, {@code game}·{@code screen} 패키지 테스트도 쓰므로 public이다.
 */
public final class PitchingLine {

    private final Integer outs;
    private int hitsAllowed;
    private int runsAllowed;
    private int earnedRuns;
    private int walksAllowed;
    private int strikeouts;
    private int homeRunsAllowed;
    private int pitchCount;
    private int wins;
    private int losses;
    private int saves;

    private PitchingLine(Integer outs) {
        this.outs = outs;
    }

    /** 잡은 아웃 수(3이면 1이닝). null이면 아웃 수를 못 받은 등판 */
    public static PitchingLine outs(Integer outs) {
        return new PitchingLine(outs);
    }

    /** 아웃 수를 못 받은 등판 */
    public static PitchingLine outsUnknown() {
        return new PitchingLine(null);
    }

    public PitchingLine hitsAllowed(int hitsAllowed) {
        this.hitsAllowed = hitsAllowed;
        return this;
    }

    public PitchingLine runsAllowed(int runsAllowed) {
        this.runsAllowed = runsAllowed;
        return this;
    }

    public PitchingLine earnedRuns(int earnedRuns) {
        this.earnedRuns = earnedRuns;
        return this;
    }

    public PitchingLine walksAllowed(int walksAllowed) {
        this.walksAllowed = walksAllowed;
        return this;
    }

    public PitchingLine strikeouts(int strikeouts) {
        this.strikeouts = strikeouts;
        return this;
    }

    public PitchingLine homeRunsAllowed(int homeRunsAllowed) {
        this.homeRunsAllowed = homeRunsAllowed;
        return this;
    }

    public PitchingLine pitchCount(int pitchCount) {
        this.pitchCount = pitchCount;
        return this;
    }

    public PitchingLine wins(int wins) {
        this.wins = wins;
        return this;
    }

    public PitchingLine losses(int losses) {
        this.losses = losses;
        return this;
    }

    public PitchingLine saves(int saves) {
        this.saves = saves;
        return this;
    }

    public Pitching build() {
        return new Pitching(outs, hitsAllowed, runsAllowed, earnedRuns, walksAllowed, strikeouts, homeRunsAllowed,
                pitchCount, wins, losses, saves);
    }
}
