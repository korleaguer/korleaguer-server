package com.korleaguer.domain;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

public interface PlayerGameTrackRepository extends JpaRepository<PlayerGameTrack, Long> {

    Optional<PlayerGameTrack> findByPlayerIdAndGamePk(long playerId, long gamePk);
}
