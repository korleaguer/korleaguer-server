package com.korleaguer.member;

import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import org.jspecify.annotations.Nullable;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import java.util.Optional;

/**
 * 앱 로그인 코드를 로그인 세션으로 바꾼다(이슈 #524). 앱 웹뷰가 연 웹 페이지({@code /auth/complete?code=…})에서 웹 서버가 부르고,
 * 응답의 세션 쿠키를 웹뷰에 넘긴다. 바깥(Caddy)에는 열지 않는다. 코드는 {@link AppLoginCodes}가 만들고 한 번만 받는다.
 */
@RestController
class AppLoginController {

    private final AppLoginCodes appCodes;
    private final AccountSession accountSession;

    AppLoginController(AppLoginCodes appCodes, AccountSession accountSession) {
        this.appCodes = appCodes;
        this.accountSession = accountSession;
    }

    /** 앱 로그인 코드 */
    record AppCodeBody(@Nullable String code) {
    }

    /**
     * 코드가 맞으면 새 로그인 세션을 만들어 쿠키로 준다. 요청에 이미 세션이 있었으면(다른 계정으로 로그인해 있었거나 로그인 전 세션)
     * 지우고 새로 만든다(남이 미리 심어 둔 세션 번호에 로그인이 적히지 않게).
     */
    @PostMapping("/api/login/app-code")
    @ApiResponse(responseCode = "204", description = "로그인했다. 응답의 세션 쿠키(kl_session)를 브라우저에 넘긴다")
    @ApiResponse(responseCode = "400", description = "코드가 없거나, 틀렸거나, 60초가 지났거나, 이미 썼다",
            content = @Content(schema = @Schema(implementation = MemberError.class)))
    ResponseEntity<?> redeem(@RequestBody AppCodeBody body, HttpServletRequest request, HttpServletResponse response) {
        Optional<Long> accountId = body.code() == null || body.code().isBlank()
                ? Optional.empty()
                : appCodes.redeem(body.code());
        if (accountId.isEmpty()) {
            return ResponseEntity.badRequest().body(new MemberError("code is missing, wrong, expired or already used"));
        }
        HttpSession existing = request.getSession(false);
        if (existing != null) {
            existing.invalidate();
        }
        accountSession.logIn(accountId.get(), request, response);
        return ResponseEntity.noContent().build();
    }
}
