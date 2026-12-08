package com.korleaguer.member;

import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * 로그인한 사람의 내 선수(이슈 #520). 웹 서버가 브라우저의 세션 쿠키를 넘겨 부른다(바깥에는 열지 않는다).
 * 로그인하지 않았으면 401(Spring Security가 답한다). 사람마다 다른 응답이라 캐시하지 않는다.
 */
@RestController
@RequestMapping("/api/me/players")
class MyPlayersController {

    private final AccountPlayers accountPlayers;

    MyPlayersController(AccountPlayers accountPlayers) {
        this.accountPlayers = accountPlayers;
    }

    @GetMapping
    @ApiResponse(responseCode = "200")
    @ApiResponse(responseCode = "401", description = "로그인하지 않았거나 계정이 없어졌다", content = @Content)
    ResponseEntity<MyPlayersBody> find(@AuthenticationPrincipal Long accountId) {
        return answer(accountPlayers.find(accountId));
    }

    /** 내 선수를 이 목록으로 통째로 바꾸고, 저장한 목록을 돌려준다(없는 선수는 빠지고 겹치면 처음 것만 남는다) */
    @PutMapping
    @ApiResponse(responseCode = "200")
    @ApiResponse(responseCode = "400", description = "목록이 없거나 빈 칸이 있거나, 겹친 것을 빼도 20명을 넘는다",
            content = @Content(schema = @Schema(implementation = MemberError.class)))
    @ApiResponse(responseCode = "401", description = "로그인하지 않았거나 계정이 없어졌다", content = @Content)
    ResponseEntity<MyPlayersBody> replace(@AuthenticationPrincipal Long accountId, @RequestBody MyPlayersBody body) {
        List<Long> playerIds = body.playerIds();
        if (playerIds == null || playerIds.stream().anyMatch(Objects::isNull)) {
            throw new IllegalArgumentException("playerIds must be a list of player ids");
        }
        return answer(accountPlayers.replace(accountId, playerIds));
    }

    @ExceptionHandler(IllegalArgumentException.class)
    ResponseEntity<MemberError> badRequest(IllegalArgumentException e) {
        return ResponseEntity.badRequest().body(new MemberError(e.getMessage()));
    }

    private static ResponseEntity<MyPlayersBody> answer(Optional<List<Long>> playerIds) {
        return playerIds.map(ids -> ResponseEntity.ok(new MyPlayersBody(ids)))
                .orElseGet(() -> ResponseEntity.status(HttpStatus.UNAUTHORIZED).build());
    }
}
