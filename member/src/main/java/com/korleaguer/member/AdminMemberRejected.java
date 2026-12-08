package com.korleaguer.member;

import org.springframework.http.HttpStatus;

/** 관리자의 회원 관리 요청을 할 수 없다(이슈 #528). 컨트롤러가 status와 {"error": code}로 답한다 */
class AdminMemberRejected extends RuntimeException {

    /** 그 계정이 없다(404) */
    static final String NOT_FOUND = "not-found";
    /** 자기 자신에게는 할 수 없다(409) */
    static final String SELF = "self";
    /** 관리자 계정은 먼저 관리자를 해제해야 대리 탈퇴할 수 있다(409) */
    static final String ADMIN_TARGET = "admin-target";
    /** 요청한 사람이 그사이 관리자에서 해제됐다(409) */
    static final String NOT_ADMIN = "not-admin";

    private final HttpStatus status;

    AdminMemberRejected(HttpStatus status, String code) {
        super(code);
        this.status = status;
    }

    HttpStatus status() {
        return status;
    }
}
