package com.korleaguer.member;

/** 저장하려는 내 선수 목록이 규칙에 맞지 않는다(이슈 #520). 400으로 답한다 */
class MyPlayersRejected extends RuntimeException {

    MyPlayersRejected(String message) {
        super(message);
    }
}
