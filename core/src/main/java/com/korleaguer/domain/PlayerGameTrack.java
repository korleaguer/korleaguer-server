package com.korleaguer.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;

import java.time.Instant;

/**
 * 한 선수의 한 경기에서 타석마다 들어온 공 기록(PlayTrack)을 JSON으로 둔 줄. (playerId, gamePk)마다 한 줄이다(이슈 #598).
 * payload는 '타석 마지막 공 번호(GamePlay.playId) → PlayTrack' 모양이고, 화면용 API가 경기 상세의 타석에 붙여 준다.
 * 경기 상세(PlayerGameDetail)와 따로 둔다: 상세 한 줄은 이미 MySQL 한 줄 크기 한계에 가깝고, 공 기록은 투수 경기면 수십 KB라
 * 상세를 한꺼번에 여러 줄 읽는 곳(영상 메뉴, 하이라이트 제목 번역)이 함께 읽으면 안 된다.
 */
@Entity
public class PlayerGameTrack {

    /** 공 기록이 하나도 없는 줄의 payload(그 선수의 타석이 없거나 MLB에 타석별 기록이 없는 경기). 줄이 있으면 다시 받지 않는다 */
    public static final String NO_TRACKS = "{}";

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    private long playerId;
    private long gamePk;

    // MySQL은 mediumtext(16MB까지)다. H2(MySQL 모드)는 같은 이름을 긴 varchar로 받아서 @Lob은 붙이지 않는다(붙이면 CLOB을 기대해
    // 시작할 때 테이블 검사가 실패한다)
    @Column(columnDefinition = "mediumtext")
    private String payload;

    private Instant fetchedAt;

    protected PlayerGameTrack() {
    }

    public PlayerGameTrack(long playerId, long gamePk) {
        this.playerId = playerId;
        this.gamePk = gamePk;
    }

    public void update(String payload, Instant fetchedAt) {
        this.payload = payload;
        this.fetchedAt = fetchedAt;
    }

    public long getPlayerId() {
        return playerId;
    }

    public long getGamePk() {
        return gamePk;
    }

    public String getPayload() {
        return payload;
    }

    public Instant getFetchedAt() {
        return fetchedAt;
    }
}
