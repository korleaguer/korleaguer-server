package com.korleaguer.support;

import java.util.Locale;

/**
 * 경기 상태. DB(Game.statusState, MinorGameSchedule.statusState)와 응답(GameLine.gameStatus)에는 value()의 소문자 글자를
 * 그대로 쓰고, 비교는 이 enum으로 한다(of로 읽는다). 웹과 경기 한 줄 문장(api의 GameSummary.notPlayed)이 이 글자를 쓴다.
 * <p>
 * MLB 상태(status.abstractGameState / codedGameState / detailedState)를 저장할 글자로 바꾸는 것은 fromMlb다. 표에 없는
 * MLB 상태는 detailedState를 소문자로(빈칸은 _) 그대로 저장한다. 그런 글자는 of로 읽으면 OTHER다.
 */
public enum GameStatus {

    /** 경기 전 */
    SCHEDULED("scheduled"),
    /** 경기 중 */
    IN_PROGRESS("in_progress"),
    /** 끝남 */
    FINAL("final"),
    /** 연기 */
    POSTPONED("postponed"),
    /** 취소 */
    CANCELED("canceled"),
    /** 지연 */
    DELAYED("delayed"),
    /** 중단 */
    SUSPENDED("suspended"),
    /** 중단(몰수 등). fromMlb가 따로 고르지 않고 MLB detailedState "Abandoned"를 그대로 옮긴 글자다 */
    ABANDONED("abandoned"),
    /** 상태를 모름(MLB가 상태를 주지 않았거나, 일정을 물었는데 경기가 없었다) */
    UNKNOWN("unknown"),
    /** 표에 없는 MLB 상태. 저장된 글자는 MLB detailedState를 옮긴 것이라 정해진 value가 없다 */
    OTHER(null);

    private final String value;

    GameStatus(String value) {
        this.value = value;
    }

    /** DB와 응답에 쓰는 글자. OTHER는 정해진 글자가 없어 부르면 안 된다 */
    public String value() {
        if (value == null) {
            throw new IllegalStateException("OTHER has no fixed value");
        }
        return value;
    }

    /** 저장된 글자를 읽는다. null은 UNKNOWN, 표에 없는 글자는 OTHER */
    public static GameStatus of(String stored) {
        if (stored == null) {
            return UNKNOWN;
        }
        for (GameStatus status : values()) {
            if (stored.equals(status.value)) {
                return status;
            }
        }
        return OTHER;
    }

    /** 점수를 보이지 않는 상태(경기 전·연기·취소). 메이저·마이너 경기 줄이 같이 쓴다 */
    public boolean notStarted() {
        return this == SCHEDULED || this == POSTPONED || this == CANCELED;
    }

    /** MLB 경기 상태를 저장할 글자로 바꾼다. 표에 없는 상태는 detailedState를 소문자로(빈칸은 _), 그것도 없으면 unknown */
    public static String fromMlb(String abstractGameState, String codedGameState, String detailedState) {
        String detailed = lower(detailedState);
        // detailedState가 더 자세하다(예: abstract는 Final인데 detailed는 Postponed).
        if (detailed.contains("postponed")) {
            return POSTPONED.value;
        }
        if (detailed.contains("cancel")) {
            return CANCELED.value;
        }
        if (detailed.contains("suspended")) {
            return SUSPENDED.value;
        }
        if (detailed.contains("delay")) {
            return DELAYED.value;
        }
        if (detailed.equals("warmup") || detailed.equals("pre-game")) {
            return SCHEDULED.value;
        }
        switch (lower(abstractGameState)) {
            case "final":
                return FINAL.value;
            case "live":
                return IN_PROGRESS.value;
            case "preview":
                return SCHEDULED.value;
            default:
                break;
        }
        String coded = codedGameState == null ? "" : codedGameState.trim().toUpperCase(Locale.ROOT);
        return switch (coded) {
            case "F", "O" -> FINAL.value;
            case "I", "M" -> IN_PROGRESS.value;
            case "S", "P" -> SCHEDULED.value;
            case "D" -> POSTPONED.value;
            case "C" -> CANCELED.value;
            case "U", "T" -> SUSPENDED.value;
            default -> detailed.isEmpty() ? UNKNOWN.value : detailed.replace(' ', '_');
        };
    }

    private static String lower(String text) {
        return text == null ? "" : text.trim().toLowerCase(Locale.ROOT);
    }
}
