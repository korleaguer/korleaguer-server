package com.korleaguer.member;

import com.korleaguer.domain.AccountRepository;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 로그인 상태(이슈 #514)와 탈퇴(이슈 #522). 웹 서버가 브라우저의 세션 쿠키를 넘겨 부른다. 로그인하지 않았으면 401이다(Spring Security가 답한다).
 * 사람마다 다른 응답이라 캐시하지 않는다(조회 응답과 따로 둔다, ARCHITECTURE.md §3 '사용자 기능').
 */
@RestController
@RequestMapping("/api/me")
class MeController {

    private final AccountRepository accounts;
    private final AccountWithdrawal withdrawal;

    MeController(AccountRepository accounts, AccountWithdrawal withdrawal) {
        this.accounts = accounts;
        this.withdrawal = withdrawal;
    }

    @GetMapping
    @ApiResponse(responseCode = "200")
    @ApiResponse(responseCode = "401", description = "로그인하지 않았거나 계정이 없어졌다", content = @Content)
    ResponseEntity<MeResponse> me(@AuthenticationPrincipal Long accountId) {
        return accounts.findById(accountId)
                .map(account -> ResponseEntity.ok(new MeResponse(account.getProvider().name(), account.isAdmin())))
                .orElseGet(() -> ResponseEntity.status(HttpStatus.UNAUTHORIZED).build());
    }

    /**
     * 탈퇴(이슈 #522): 계정과 내 선수를 지우고, 모든 기기를 로그아웃시키고, 카카오 앱 연결을 끊는다. 되돌릴 수 없다.
     * 계정을 먼저 지운다(실패하면 로그인한 채 남아 다시 시도할 수 있다). 이 기기의 세션은 마지막에 여기서 끊어 세션 쿠키도
     * 지우게 한다(응답에 만료된 쿠키가 나간다). 마지막 관리자는 막는다(이슈 #543): 관리자가 0명이면 다시 지정할 사람이 없다.
     */
    @DeleteMapping
    @ApiResponse(responseCode = "204", description = "탈퇴했다. 계정이 이미 없었어도 같다")
    @ApiResponse(responseCode = "401", description = "로그인하지 않았다", content = @Content)
    @ApiResponse(responseCode = "409", description = "마지막 관리자다(last-admin). 다른 사람을 먼저 관리자로 지정한다",
            content = @Content(schema = @Schema(implementation = MemberError.class)))
    ResponseEntity<Void> withdraw(@AuthenticationPrincipal Long accountId, HttpServletRequest request) {
        withdrawal.withdraw(accountId);
        HttpSession session = request.getSession(false);
        if (session != null) {
            session.invalidate();
        }
        return ResponseEntity.noContent().build();
    }

    @ExceptionHandler(AdminMemberRejected.class)
    ResponseEntity<MemberError> rejected(AdminMemberRejected e) {
        return ResponseEntity.status(e.status()).body(new MemberError(e.getMessage()));
    }
}
