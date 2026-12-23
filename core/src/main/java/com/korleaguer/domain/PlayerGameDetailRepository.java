package com.korleaguer.domain;

import org.springframework.data.domain.Limit;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface PlayerGameDetailRepository extends JpaRepository<PlayerGameDetail, Long> {

    Optional<PlayerGameDetail> findByPlayerIdAndGamePk(long playerId, long gamePk);

    /** 주어진 경기들의 상세(모든 선수 것). 영상 메뉴가 한 시즌 하이라이트를 한 번에 모을 때 쓴다(이슈 #516) */
    List<PlayerGameDetail> findByGamePkIn(Collection<Long> gamePks);

    /**
     * 굳은 상세 가운데 공 기록 줄(player_game_track)이 없는 (선수, 경기)를 경기 번호가 큰 것부터(이슈 #601).
     * 공 기록을 저장하기 전에 받아 굳은 지난 경기를 채울 때 쓴다. 다 채우면 빈 목록이다.
     * 상세 payload는 읽지 않는다(처음에는 천 줄 가까이 나온다)
     */
    @Query("""
            select new com.korleaguer.domain.PlayerGameKey(d.playerId, d.gamePk) from PlayerGameDetail d
            where d.complete = true
              and not exists (select 1 from PlayerGameTrack t where t.playerId = d.playerId and t.gamePk = d.gamePk)
            order by d.gamePk desc
            """)
    List<PlayerGameKey> findCompleteWithoutTrack();

    /** 번호가 before보다 작은 줄을 큰 번호부터 limit개(저장된 상세를 한 묶음씩 훑을 때: 하이라이트 제목 번역) */
    List<PlayerGameDetail> findByIdLessThanOrderByIdDesc(long before, Limit limit);
}
