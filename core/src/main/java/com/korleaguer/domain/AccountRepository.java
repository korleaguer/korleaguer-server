package com.korleaguer.domain;

import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;

import java.util.Optional;

public interface AccountRepository extends JpaRepository<Account, Long> {

    Optional<Account> findByProviderAndProviderSubject(Account.Provider provider, String providerSubject);

    /** 계정 줄을 잠그고 읽는다(트랜잭션이 끝날 때까지). 같은 계정의 내 선수 저장이 겹치지 않고 차례로 돌게 한다(이슈 #520) */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select a from Account a where a.id = :id")
    Optional<Account> findByIdForUpdate(long id);
}
