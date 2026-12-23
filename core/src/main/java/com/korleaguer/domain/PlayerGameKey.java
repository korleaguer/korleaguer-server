package com.korleaguer.domain;

/**
 * 선수 한 명의 경기 하나를 가리키는 (선수, 경기) 쌍. 긴 payload 없이 어느 줄인지만 읽을 때 쓴다.
 */
public record PlayerGameKey(long playerId, long gamePk) {
}
