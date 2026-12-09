package com.korleaguer.member;

import com.korleaguer.domain.Account;
import com.korleaguer.domain.AdminAudit;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import jakarta.servlet.http.HttpServletRequest;
import org.jspecify.annotations.Nullable;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 관리자 회원 관리(이슈 #528). 웹 서버가 관리자의 세션 쿠키를 넘겨 부른다. 관리자가 아니면 403, 로그인하지 않았으면 401이다
 * (MemberSecurityConfig·AdminOnly). 바꾸는 요청은 작업 기록(AdminAuditFilter)에 남고, 설명({@link AdminAudit#DETAIL})은
 * 막힌 요청도 알아볼 수 있게 일을 하기 전에 붙인다. 할 수 없는 요청은 404·409와 {"error": 까닭}으로 답한다({@link AdminMemberRejected}).
 */
@RestController
@RequestMapping("/api/admin/members")
class AdminMembersController {

    private final MemberAdministration administration;

    AdminMembersController(MemberAdministration administration) {
        this.administration = administration;
    }

    /**
     * 회원 목록 한 쪽(가입이 늦은 순, 한 쪽 50명). provider·role을 주면 그것만 거른다. page가 0보다 작으면 0쪽이고,
     * {@link MemberAdministration#MAX_PAGE}보다 크면 400이다
     */
    @GetMapping
    @ApiResponse(responseCode = "200")
    @ApiResponse(responseCode = "400", description = "provider·role·page가 목록에 없는 값이거나 page가 10000보다 크다",
            content = @Content)
    @ApiResponse(responseCode = "401", description = "로그인하지 않았다", content = @Content)
    @ApiResponse(responseCode = "403", description = "관리자가 아니다", content = @Content)
    ResponseEntity<AdminMembers> list(@RequestParam(required = false) Account.@Nullable Provider provider,
                                      @RequestParam(required = false) Account.@Nullable Role role,
                                      @RequestParam(defaultValue = "0") int page) {
        if (page > MemberAdministration.MAX_PAGE) {
            return ResponseEntity.badRequest().build();
        }
        return ResponseEntity.ok(administration.list(provider, role, page));
    }

    @GetMapping("/{id}")
    @ApiResponse(responseCode = "200")
    @ApiResponse(responseCode = "401", description = "로그인하지 않았다", content = @Content)
    @ApiResponse(responseCode = "403", description = "관리자가 아니다", content = @Content)
    @ApiResponse(responseCode = "404", description = "그 계정이 없다", content = @Content)
    ResponseEntity<AdminMembers.Detail> find(@AuthenticationPrincipal Long actorId, @PathVariable long id) {
        return ResponseEntity.of(administration.find(actorId, id));
    }

    /** 그 회원의 모든 기기를 로그아웃시킨다. 자기 자신은 막는다(로그아웃을 쓴다) */
    @DeleteMapping("/{id}/sessions")
    @ApiResponse(responseCode = "204", description = "모든 세션을 지웠다(세션이 없었어도 같다)")
    @ApiResponse(responseCode = "401", description = "로그인하지 않았다", content = @Content)
    @ApiResponse(responseCode = "403", description = "관리자가 아니다", content = @Content)
    @ApiResponse(responseCode = "404", description = "그 계정이 없다(not-found)",
            content = @Content(schema = @Schema(implementation = MemberError.class)))
    @ApiResponse(responseCode = "409", description = "자기 자신이다(self)",
            content = @Content(schema = @Schema(implementation = MemberError.class)))
    ResponseEntity<Void> disconnect(@AuthenticationPrincipal Long actorId, @PathVariable long id,
                                    HttpServletRequest request) {
        request.setAttribute(AdminAudit.DETAIL, "회원 " + id + " 로그인 끊기");
        int removed = administration.disconnect(actorId, id);
        request.setAttribute(AdminAudit.DETAIL, "회원 " + id + " 로그인 " + removed + "개 끊기");
        return ResponseEntity.noContent().build();
    }

    /**
     * 관리자 대리 탈퇴: 계정·내 선수·모든 세션을 지우고 카카오 앱 연결을 끊는다(스스로 탈퇴할 때와 같은 일). 되돌릴 수 없다.
     * 자기 자신과 관리자 계정은 막는다(관리자는 먼저 해제한다)
     */
    @DeleteMapping("/{id}")
    @ApiResponse(responseCode = "204", description = "탈퇴시켰다")
    @ApiResponse(responseCode = "401", description = "로그인하지 않았다", content = @Content)
    @ApiResponse(responseCode = "403", description = "관리자가 아니다", content = @Content)
    @ApiResponse(responseCode = "404", description = "그 계정이 없다(not-found)",
            content = @Content(schema = @Schema(implementation = MemberError.class)))
    @ApiResponse(responseCode = "409", description = "자기 자신(self)이거나 관리자 계정(admin-target)이다",
            content = @Content(schema = @Schema(implementation = MemberError.class)))
    ResponseEntity<Void> withdraw(@AuthenticationPrincipal Long actorId, @PathVariable long id,
                                  HttpServletRequest request) {
        request.setAttribute(AdminAudit.DETAIL, "회원 " + id + " 대리 탈퇴");
        Account.Provider provider = administration.withdraw(actorId, id);
        request.setAttribute(AdminAudit.DETAIL, "회원 " + id + "(" + providerName(provider) + ") 대리 탈퇴");
        return ResponseEntity.noContent().build();
    }

    /** 관리자 지정(ADMIN)·해제(USER). 자기 자신 해제를 막아 이 API로는 관리자가 0명이 되지 않는다(마지막 관리자의 탈퇴는 MeController가 막는다) */
    @PutMapping("/{id}/role")
    @ApiResponse(responseCode = "204", description = "바꿨다(이미 그 역할이었어도 같다)")
    @ApiResponse(responseCode = "400", description = "role이 없거나 목록에 없는 값이다", content = @Content)
    @ApiResponse(responseCode = "401", description = "로그인하지 않았다", content = @Content)
    @ApiResponse(responseCode = "403", description = "관리자가 아니다", content = @Content)
    @ApiResponse(responseCode = "404", description = "그 계정이 없다(not-found)",
            content = @Content(schema = @Schema(implementation = MemberError.class)))
    @ApiResponse(responseCode = "409",
            description = "자기 자신 해제(self), 요청한 사람이 그사이 다른 관리자에게 해제됨(not-admin)",
            content = @Content(schema = @Schema(implementation = MemberError.class)))
    ResponseEntity<Void> changeRole(@AuthenticationPrincipal Long actorId, @PathVariable long id,
                                    @RequestBody AdminMembers.RoleChange body, HttpServletRequest request) {
        if (body.role() == null) {
            return ResponseEntity.badRequest().build();
        }
        request.setAttribute(AdminAudit.DETAIL,
                "회원 " + id + (body.role() == Account.Role.ADMIN ? " 관리자 지정" : " 관리자 해제"));
        administration.changeRole(actorId, id, body.role());
        return ResponseEntity.noContent().build();
    }

    @ExceptionHandler(AdminMemberRejected.class)
    ResponseEntity<MemberError> rejected(AdminMemberRejected e) {
        return ResponseEntity.status(e.status()).body(new MemberError(e.getMessage()));
    }

    private static String providerName(Account.Provider provider) {
        return switch (provider) {
            case KAKAO -> "카카오";
            case GOOGLE -> "구글";
        };
    }
}
