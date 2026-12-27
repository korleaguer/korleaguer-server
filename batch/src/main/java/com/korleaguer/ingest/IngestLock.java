package com.korleaguer.ingest;

import org.springframework.stereotype.Component;

import java.util.concurrent.locks.ReentrantLock;

/**
 * 수집은 한 번에 하나만 돈다. 이미 다른 수집이 잡고 있으면 기다리지 않고 IngestAlreadyRunningException을 던진다
 * (관리용 수집 엔드포인트는 409를 주고, 스케줄·시작 수집은 그 차례를 건너뛴다).
 * 잠금은 이 프로세스 메모리에만 있다(서버가 두 대가 되면 깨지는 상태, ARCHITECTURE-DETAILS.md '규모').
 */
@Component
public class IngestLock {

    private final ReentrantLock lock = new ReentrantLock();

    /** 잠금을 잡는다. 이미 다른 수집이 잡고 있으면 기다리지 않고 IngestAlreadyRunningException을 던진다. */
    public void acquire() {
        if (!lock.tryLock()) {
            throw new IngestAlreadyRunningException();
        }
    }

    /** 지금 어느 수집이 잠금을 잡고 있는지(관리자 화면의 '도는 중' 표시와 실행 버튼의 409). 보는 순간의 값이라 곧 바뀔 수 있다 */
    public boolean running() {
        return lock.isLocked();
    }

    /** 잡은 잠금을 푼다. acquire가 성공한 스레드가 finally에서 부른다. */
    public void release() {
        lock.unlock();
    }
}
