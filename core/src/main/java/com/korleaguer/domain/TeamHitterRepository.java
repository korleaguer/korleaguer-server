package com.korleaguer.domain;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface TeamHitterRepository extends JpaRepository<TeamHitter, Long> {

    List<TeamHitter> findBySeasonAndMlbTeamId(int season, Long mlbTeamId);
}
