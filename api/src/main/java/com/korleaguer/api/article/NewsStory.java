package com.korleaguer.api.article;

/**
 * 며칠 동안 여러 기사가 따라가는 이야기 하나(뉴스 탭 맨 위 알약, 이슈 #618).
 *
 * @param name  이야기 이름(예: "키움 복귀설"). 이 이름을 story로 그대로 넘기면 그 이야기 기사만 나온다
 * @param count 지금 범위(전체·선수)에서 최근 7일에 나온 이 이야기의 줄 수(같은 기사는 한 줄)
 */
public record NewsStory(String name, int count) {
}
