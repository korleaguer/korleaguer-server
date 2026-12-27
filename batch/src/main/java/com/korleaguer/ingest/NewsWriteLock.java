package com.korleaguer.ingest;

import org.springframework.stereotype.Component;

import java.util.concurrent.locks.ReentrantLock;

/**
 * 기사를 읽어 두고 AI를 부른 뒤 저장하는 일(요약 NewsEnricher, 거론 구단 고르기 NewsTagger, 이야기 이름 붙이기 NewsStoryTagger)을 한 번에 하나만 하게 하는 잠금.
 * 모두 기사를 먼저 읽고 몇 초에서 몇십 초 뒤에 그 기사 전체를 저장한다. 관리자의 다시 요약(이슈 #530)이 이 사이에 끼면
 * 한쪽이 읽어 둔 옛 기사로 다른 쪽이 붙인 요약이나 거론 구단 고른 결과를 덮어쓴다. 스케줄은 기다리고(lock), 관리자 요청은
 * 기다리지 않는다(tryLock). 같은 스레드에서 다시 잡을 수 있다.
 */
@Component
public class NewsWriteLock {

    private final ReentrantLock lock = new ReentrantLock();

    /** 잡을 때까지 기다린다 */
    void lock() {
        lock.lock();
    }

    /** 지금 잡을 수 있으면 잡고 true, 다른 일이 잡고 있으면 바로 false */
    boolean tryLock() {
        return lock.tryLock();
    }

    void unlock() {
        lock.unlock();
    }
}
