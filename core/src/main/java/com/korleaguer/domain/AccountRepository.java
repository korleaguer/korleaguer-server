package com.korleaguer.domain;

import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;

import org.jspecify.annotations.Nullable;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

public interface AccountRepository extends JpaRepository<Account, Long> {

    Optional<Account> findByProviderAndProviderSubject(Account.Provider provider, String providerSubject);

    /** 계정 줄을 잠그고 읽는다(트랜잭션이 끝날 때까지). 같은 계정의 내 선수 저장이 겹치지 않고 차례로 돌게 한다(이슈 #520) */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select a from Account a where a.id = :id")
    Optional<Account> findByIdForUpdate(long id);

    /** 그 공급자로 만든 계정 수(관리자 대시보드) */
    long countByProvider(Account.Provider provider);

    /** since 뒤(같은 시각 포함)에 만든 계정 수(관리자 대시보드의 최근 가입) */
    long countByCreatedAtGreaterThanEqual(Instant since);

    /** 관리자 회원 목록(이슈 #528). provider·role이 null이면 거르지 않는다 */
    @Query("select a from Account a where (:provider is null or a.provider = :provider) and (:role is null or a.role = :role)")
    Page<Account> search(Account.@Nullable Provider provider, Account.@Nullable Role role, Pageable pageable);

    /**
     * 그 역할의 계정을 모두 잠그고 읽는다(트랜잭션이 끝날 때까지). 관리자 둘이 서로를 동시에 해제해 관리자가 0명이 되는 것을 막는다
     * (이슈 #528). 관리자는 몇 명뿐이라 모두 잠가도 짧다
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select a from Account a where a.role = :role order by a.id")
    List<Account> findByRoleForUpdate(Account.Role role);
}
