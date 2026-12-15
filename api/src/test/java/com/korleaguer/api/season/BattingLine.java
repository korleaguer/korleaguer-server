package com.korleaguer.api.season;

import com.korleaguer.domain.Batting;

/**
 * 테스트용 타격 기록. 숫자 14개를 늘어놓지 않고 쓰는 칸의 이름만 적는다: {@code BattingLine.atBats(4).hits(2).build()}.
 * 적지 않은 칸은 0이고, 타석과 루타는 적은 값으로 계산한다(MLB 응답도 늘 이 두 칸을 채워 준다). {@link PitchingLine}처럼
 * {@code game} 패키지 테스트도 쓰므로 public이다.
 */
public final class BattingLine {

    private final int atBats;
    private int runs;
    private int hits;
    private Integer doubles = 0;
    private Integer triples = 0;
    private int homeRuns;
    private int rbi;
    private int walks;
    private int strikeouts;
    private int hitByPitch;
    private int stolenBases;
    private int sacFlies;
    private boolean totalsKnown = true;
    private boolean totalBasesKnown = true;
    private Integer plateAppearances;
    private Integer totalBases;

    private BattingLine(int atBats) {
        this.atBats = atBats;
    }

    public static BattingLine atBats(int atBats) {
        return new BattingLine(atBats);
    }

    public BattingLine runs(int runs) {
        this.runs = runs;
        return this;
    }

    public BattingLine hits(int hits) {
        this.hits = hits;
        return this;
    }

    public BattingLine doubles(int doubles) {
        this.doubles = doubles;
        return this;
    }

    public BattingLine triples(int triples) {
        this.triples = triples;
        return this;
    }

    public BattingLine homeRuns(int homeRuns) {
        this.homeRuns = homeRuns;
        return this;
    }

    public BattingLine rbi(int rbi) {
        this.rbi = rbi;
        return this;
    }

    public BattingLine walks(int walks) {
        this.walks = walks;
        return this;
    }

    public BattingLine strikeouts(int strikeouts) {
        this.strikeouts = strikeouts;
        return this;
    }

    public BattingLine hitByPitch(int hitByPitch) {
        this.hitByPitch = hitByPitch;
        return this;
    }

    public BattingLine stolenBases(int stolenBases) {
        this.stolenBases = stolenBases;
        return this;
    }

    public BattingLine sacFlies(int sacFlies) {
        this.sacFlies = sacFlies;
        return this;
    }

    /** 2루타·3루타 칸이 없는 옛 기록 */
    public BattingLine withoutExtraBases() {
        this.doubles = null;
        this.triples = null;
        return this;
    }

    /** 타석·루타 칸이 비어 있는 기록 */
    public BattingLine withoutTotals() {
        this.totalsKnown = false;
        return this;
    }

    /** 루타 칸만 비어 있는 기록(타석은 계산한다) */
    public BattingLine withoutTotalBases() {
        this.totalBasesKnown = false;
        return this;
    }

    /** 다른 칸에서 계산한 것과 다른 타석(희생번트 등) */
    public BattingLine plateAppearances(int plateAppearances) {
        this.plateAppearances = plateAppearances;
        return this;
    }

    public BattingLine totalBases(int totalBases) {
        this.totalBases = totalBases;
        return this;
    }

    public Batting build() {
        if (!totalBasesKnown && totalBases != null) {
            throw new IllegalStateException("totalBases와 withoutTotalBases를 함께 쓸 수 없다");
        }
        int extra = doubles == null ? 0 : doubles + 2 * triples;
        int bases = hits + extra + 3 * homeRuns;
        return new Batting(atBats, runs, hits, doubles, triples, homeRuns, rbi, walks, strikeouts, hitByPitch, stolenBases,
                sacFlies,
                !totalsKnown ? null : plateAppearances != null ? plateAppearances : atBats + walks + hitByPitch + sacFlies,
                !totalsKnown || !totalBasesKnown ? null : totalBases != null ? totalBases : Integer.valueOf(bases));
    }
}
