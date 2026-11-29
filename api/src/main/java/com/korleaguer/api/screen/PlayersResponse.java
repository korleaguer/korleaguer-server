package com.korleaguer.api.screen;

import com.korleaguer.api.player.PlayerSummary;

import java.util.List;

/**
 * GET /api/players: 등록 선수 목록(id 순). 배열을 그대로 내보내지 않고 객체로 감싸, 나중에 칸을 더해도 받는 쪽이 깨지지 않게 한다.
 * 선수가 없으면 players가 빈 목록이다.
 */
public record PlayersResponse(List<PlayerSummary> players) {
}
