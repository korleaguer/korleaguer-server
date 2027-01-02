package com.korleaguer.domain;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

import java.util.Collection;
import java.util.List;

public interface GameRecapRepository extends JpaRepository<GameRecap, Long> {

    /** 주어진 경기들의 하이라이트. 영상 메뉴가 한 번에 모을 때 쓴다 */
    List<GameRecap> findByGamePkIn(Collection<Long> gamePks);

    /**
     * 굳은 상세에 우리 선수 영상이 있는데 경기 하이라이트 줄이 없는 경기 번호를 큰 것부터(이슈 #629).
     * 하이라이트를 저장하기 전에 받아 굳은 지난 경기를 채울 때 쓴다. 다 채우면 빈 목록이다.
     * 우리 선수 영상이 없는 경기는 영상 목록에 나오지 않아 묻지 않는다. 상세 JSON은 수집이 빈칸 없이 쓰므로 빈 목록은 늘 "highlights":[]다
     */
    @Query("""
            select distinct d.gamePk from PlayerGameDetail d
            where d.complete = true
              and d.payload not like '%"highlights":[]%'
              and not exists (select 1 from GameRecap r where r.gamePk = d.gamePk)
            order by d.gamePk desc
            """)
    List<Long> findGamesWithVideosButNoRecap();
}
