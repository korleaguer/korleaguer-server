package com.korleaguer.member;

import com.korleaguer.domain.Account;
import io.swagger.v3.oas.annotations.media.Schema;

import java.time.Instant;
import java.util.List;

/**
 * 관리자 회원 목록 한 쪽(이슈 #528). 가입이 늦은 순이다. 우리는 이름·이메일을 받지 않아 공급자 회원번호의 앞 몇 글자로만 알아본다.
 *
 * @param members    이 쪽의 회원
 * @param page       이 쪽 번호(0부터)
 * @param totalPages 전체 쪽 수. 회원이 없으면 0
 * @param total      거른 뒤 전체 회원 수
 */
public record AdminMembers(List<Member> members, int page, int totalPages, long total) {

    /**
     * 회원 한 명
     *
     * @param subjectHint  공급자 회원번호의 앞 네 글자와 '…'. 전체 번호는 내보내지 않는다
     * @param playerCount  저장한 내 선수 수
     * @param sessionCount 끝나지 않은 로그인 세션 수(기기마다 하나)
     */
    public record Member(long id, @Schema(allowableValues = {"KAKAO", "GOOGLE"}) String provider, String subjectHint,
                         @Schema(allowableValues = {"USER", "ADMIN"}) String role, Instant createdAt,
                         Instant lastLoginAt, int playerCount, int sessionCount) {
    }

    /**
     * 회원 한 명 자세히
     *
     * @param players  내 선수(화면 순서). 지금 선수 표에 없는 선수는 빠진다
     * @param sessions 끝나지 않은 로그인 세션(마지막으로 쓴 시각이 늦은 순). 세션 번호는 내보내지 않는다
     * @param self     이 요청을 한 관리자 자신인가(웹이 자기 자신에게는 막힌 버튼을 숨긴다)
     */
    public record Detail(Member member, List<PlayerName> players, List<LoginSession> sessions, boolean self) {
    }

    public record PlayerName(long id, String name) {
    }

    /**
     * 로그인 세션 하나
     *
     * @param createdAt    로그인한 시각
     * @param lastAccessAt 마지막으로 쓴 시각
     * @param expiresAt    쓰지 않으면 끝나는 시각
     */
    public record LoginSession(Instant createdAt, Instant lastAccessAt, Instant expiresAt) {
    }

    /** 역할 바꾸기 요청 본문. 목록에 없는 값이면 400이다 */
    public record RoleChange(Account.Role role) {
    }
}
