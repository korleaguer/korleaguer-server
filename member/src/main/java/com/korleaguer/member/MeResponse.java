package com.korleaguer.member;

import io.swagger.v3.oas.annotations.media.Schema;

/**
 * 로그인 상태. provider는 어느 공급자로 로그인했는지(KAKAO, GOOGLE, domain.Account.Provider 이름).
 * admin은 관리자 계정인지(이슈 #526). 웹이 관리자 화면(/admin)을 보일지 정한다. 관리자 API는 이 값과 따로 요청마다 다시 막는다
 */
public record MeResponse(@Schema(allowableValues = {"KAKAO", "GOOGLE"}) String provider, boolean admin) {
}
