package com.korleaguer.member;

import io.swagger.v3.oas.annotations.media.Schema;

/** 로그인 상태. provider는 어느 공급자로 로그인했는지(KAKAO, GOOGLE, domain.Account.Provider 이름) */
public record MeResponse(@Schema(allowableValues = {"KAKAO", "GOOGLE"}) String provider) {
}
