package com.korleaguer.domain;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface TeamStandingRepository extends JpaRepository<TeamStanding, Long> {

    List<TeamStanding> findBySeason(int season);

    Optional<TeamStanding> findBySeasonAndMlbTeamId(int season, Long mlbTeamId);

    /** 한 지구의 팀들. 순서는 정하지 않는다(부르는 쪽이 순위로 줄 세운다) */
    List<TeamStanding> findBySeasonAndDivisionId(int season, Long divisionId);
}
