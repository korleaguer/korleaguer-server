package com.korleaguer.api.player;

import org.jspecify.annotations.Nullable;

/**
 * 이동 기록의 종류. MoveLabels가 MLB 종류 코드(typeCode)와 설명 글로 정한다. 상태를 정하는 곳(이동 연표 띠, 달별 상태)은
 * 화면에 보일 한국어 이름이 아니라 이 종류로 가른다. 이름을 다듬어도 상태 판단이 바뀌지 않게 하려는 것이다.
 * 괄호 안은 그 종류가 나오는 MLB 코드다.
 */
public enum MoveKind {
    /** 마이너 강등(OPT) */
    OPTIONED("마이너 강등(옵션)"),
    /** 메이저 콜업(CU), 마이너 계약을 사 와서 메이저 명단에 올림(SE) */
    CALLED_UP("메이저 콜업"),
    /** 마이너 이관(OUT) */
    OUTRIGHTED("마이너 이관(아웃라이트)"),
    /** 지명 할당(DES) */
    DESIGNATED("지명 할당(DFA)"),
    /** 트레이드(TR) */
    TRADED("트레이드"),
    /** FA 계약(SFA) */
    SIGNED_FREE_AGENT("계약"),
    /** 그 밖의 계약(SGN). 이동 연표 띠는 SFA만 소속을 바꾸고 SGN은 그대로 두어 따로 둔다 */
    SIGNED("계약"),
    /** 선수가 FA를 선택(DFA, "Declared Free Agency") */
    FREE_AGENT("FA 선언"),
    /** 방출(REL) */
    RELEASED("방출"),
    /** 웨이버 클레임(CLW) */
    CLAIMED("웨이버 클레임"),
    /** 출장 정지(SU, 또는 SC의 설명 글) */
    SUSPENDED("출장 정지"),
    /** 출장 정지 해제(SU, 또는 SC의 설명 글) */
    SUSPENSION_LIFTED("출장 정지 해제"),
    /** 재활 경기 배정(ASG) */
    REHAB_ASSIGNMENT("재활 경기 배정"),
    /** 스프링캠프 초청(ASG) */
    SPRING_INVITE("스프링캠프 초청"),
    /** 그 밖의 팀 배정(ASG) */
    TEAM_ASSIGNMENT("팀 배정"),
    /** 부상자 명단 등재(SC) */
    INJURED_LIST_PLACED("부상자 명단 등재"),
    /** 부상자 명단 사이 이동, 예: 10일 → 60일(SC) */
    INJURED_LIST_TRANSFERRED("부상자 명단 이동"),
    /** 부상자 명단 해제(SC) */
    INJURED_LIST_ACTIVATED("부상자 명단 해제"),
    /** 표에 없는 코드. 이름은 MLB의 영어 종류 설명(typeDesc)을 쓴다(MoveLabels.korean) */
    UNLISTED(null);

    private final @Nullable String korean;

    MoveKind(@Nullable String korean) {
        this.korean = korean;
    }

    /** 팬에게 보일 이름. 표에 없는 코드(UNLISTED)는 이 값이 없고 MoveLabels.korean이 정한다 */
    @Nullable String korean() {
        return korean;
    }
}
