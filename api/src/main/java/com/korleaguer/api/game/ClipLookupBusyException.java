package com.korleaguer.api.game;

/** 공 영상 주소를 밖에 묻는 조회가 이미 정해 둔 수만큼 돌고 있다. 기다리지 않고 '잠시 뒤 다시'(503)로 답한다 */
public class ClipLookupBusyException extends RuntimeException {

    public ClipLookupBusyException(String playId) {
        super("clip lookup busy: " + playId);
    }
}
