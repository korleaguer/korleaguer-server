package com.korleaguer.member;

import java.util.List;

/** 내 선수 id 목록, 화면 순서대로(이슈 #520). 읽을 때와 바꿀 때 같은 모양이다 */
public record MyPlayersBody(List<Long> playerIds) {
}
