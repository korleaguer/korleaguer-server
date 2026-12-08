package com.korleaguer.domain;

import org.springframework.data.domain.Limit;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface PlayerGameDetailRepository extends JpaRepository<PlayerGameDetail, Long> {

    Optional<PlayerGameDetail> findByPlayerIdAndGamePk(long playerId, long gamePk);

    /** 주어진 경기들의 상세(모든 선수 것). 영상 메뉴가 한 시즌 하이라이트를 한 번에 모을 때 쓴다(이슈 #516) */
    List<PlayerGameDetail> findByGamePkIn(Collection<Long> gamePks);

    /** 번호가 before보다 작은 줄을 큰 번호부터 limit개(저장된 상세를 한 묶음씩 훑을 때: 하이라이트 제목 번역) */
    List<PlayerGameDetail> findByIdLessThanOrderByIdDesc(long before, Limit limit);
}
