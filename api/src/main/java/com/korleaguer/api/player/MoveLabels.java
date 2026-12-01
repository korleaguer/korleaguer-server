package com.korleaguer.api.player;

import org.jspecify.annotations.Nullable;

import java.util.Locale;

/**
 * MLB 이동 기록(transactions)의 종류(typeCode)를 이동 종류(MoveKind)와 짧은 한국어 이름으로 바꾼다.
 * <ul>
 *   <li>선수 상태 변경(SC)은 설명 글에서 부상자 명단·출장 정지만 골라 종류를 붙이고, 나머지는 null(화면에서 뺀다)이다.</li>
 *   <li>팀 배정(ASG)은 설명 글로 재활 경기·스프링캠프 초청을 가른다.</li>
 *   <li>등번호 변경(NUM)은 팀을 옮긴 기록이 아니라서 null(화면에서 뺀다)이다.</li>
 *   <li>표에 없는 종류는 UNLISTED이고 이름은 영어 typeDesc를 그대로 쓴다. typeDesc에 "Signed"가 들어 있으면 "계약"이다.
 *       typeDesc도 없으면 null(화면에서 뺀다)이다.</li>
 * </ul>
 * 상태를 정하는 곳은 kind로 가르고, 화면에 보일 글은 korean을 쓴다. 둘은 같은 줄에 대해 함께 null이다.
 */
public final class MoveLabels {

    private MoveLabels() {
    }

    /** 이동 종류. null이면 보여 주지 않는 줄이다 */
    public static @Nullable MoveKind kind(String typeCode, String typeDesc, String description) {
        String code = typeCode == null ? "" : typeCode.trim().toUpperCase(Locale.ROOT);
        String text = description == null ? "" : description.toLowerCase(Locale.ROOT);
        return switch (code) {
            case "OPT" -> MoveKind.OPTIONED;
            // SE: 마이너 선수의 계약을 사 와서(Selected) 메이저 명단에 올린다.
            case "CU", "SE" -> MoveKind.CALLED_UP;
            case "OUT" -> MoveKind.OUTRIGHTED;
            case "DES" -> MoveKind.DESIGNATED;
            case "TR" -> MoveKind.TRADED;
            case "SFA" -> MoveKind.SIGNED_FREE_AGENT;
            case "SGN" -> MoveKind.SIGNED;
            // DFA는 MLB 코드에서 "Declared Free Agency"(선수가 FA를 선택)다. 지명 할당은 DES다.
            case "DFA" -> MoveKind.FREE_AGENT;
            case "REL" -> MoveKind.RELEASED;
            case "CLW" -> MoveKind.CLAIMED;
            case "SU" -> suspension(text);
            case "ASG" -> assignment(text);
            case "SC" -> statusChange(text);
            case "NUM" -> null;
            default -> typeDesc == null ? null : MoveKind.UNLISTED;
        };
    }

    /** 팬에게 보일 이름. null이면 보여 주지 않는 줄이다. */
    public static @Nullable String korean(String typeCode, String typeDesc, String description) {
        MoveKind kind = kind(typeCode, typeDesc, description);
        if (kind == null) {
            return null;
        }
        if (kind == MoveKind.UNLISTED) {
            return typeDesc.contains("Signed") ? MoveKind.SIGNED.korean() : typeDesc;
        }
        return kind.korean();
    }

    private static @Nullable MoveKind statusChange(String text) {
        if (text.contains("injured list")) {
            if (text.contains("activated") || text.contains("reinstated")) {
                return MoveKind.INJURED_LIST_ACTIVATED;
            }
            return text.contains("transferred") ? MoveKind.INJURED_LIST_TRANSFERRED : MoveKind.INJURED_LIST_PLACED;
        }
        if (text.contains("suspend")) {
            return suspension(text);
        }
        // "roster status changed", 그냥 "activated"(무슨 명단에서인지 모름) 등
        return null;
    }

    private static MoveKind suspension(String text) {
        return text.contains("reinstated") || text.contains("activated")
                ? MoveKind.SUSPENSION_LIFTED : MoveKind.SUSPENDED;
    }

    private static MoveKind assignment(String text) {
        if (text.contains("rehab assignment")) {
            return MoveKind.REHAB_ASSIGNMENT;
        }
        if (text.contains("spring training")) {
            return MoveKind.SPRING_INVITE;
        }
        return MoveKind.TEAM_ASSIGNMENT;
    }
}
