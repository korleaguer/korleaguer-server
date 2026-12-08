package com.korleaguer.member;

import com.korleaguer.domain.AccountRepository;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 로그인 상태(이슈 #514). 웹 서버가 브라우저의 세션 쿠키를 넘겨 부른다. 로그인하지 않았으면 401이다(Spring Security가 답한다).
 * 사람마다 다른 응답이라 캐시하지 않는다(조회 응답과 따로 둔다, ARCHITECTURE.md §3 '사용자 기능').
 */
@RestController
@RequestMapping("/api/me")
class MeController {

    private final AccountRepository accounts;

    MeController(AccountRepository accounts) {
        this.accounts = accounts;
    }

    @GetMapping
    @ApiResponse(responseCode = "200")
    @ApiResponse(responseCode = "401", description = "로그인하지 않았거나 계정이 없어졌다", content = @Content)
    ResponseEntity<MeResponse> me(@AuthenticationPrincipal Long accountId) {
        return accounts.findById(accountId)
                .map(account -> ResponseEntity.ok(new MeResponse(account.getProvider().name())))
                .orElseGet(() -> ResponseEntity.status(HttpStatus.UNAUTHORIZED).build());
    }
}
