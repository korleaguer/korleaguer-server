package com.korleaguer.domain;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;

public interface AppLoginCodeRepository extends JpaRepository<AppLoginCode, String> {

    /** 코드를 지우고 지운 줄 수를 돌려준다. 같은 코드를 동시에 두 번 바꾸려 해도 1을 받는 쪽은 하나뿐이다 */
    @Modifying
    @Transactional
    @Query("delete from AppLoginCode c where c.codeHash = :codeHash")
    int deleteByCodeHash(String codeHash);

    /** 만료된 코드를 지운다. 바꾸지 않고 버려진 코드(앱을 닫음 등)가 쌓이지 않게 한다 */
    @Modifying
    @Transactional
    @Query("delete from AppLoginCode c where c.expiresAt <= :now")
    int deleteExpired(Instant now);
}
