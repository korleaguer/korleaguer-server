package com.korleaguer.member;

/** 사용자 기능 주소의 오류 본문. 조회 API의 오류(api 모듈 ErrorResponse)와 같은 모양({"error": ...})이다 */
public record MemberError(String error) {
}
