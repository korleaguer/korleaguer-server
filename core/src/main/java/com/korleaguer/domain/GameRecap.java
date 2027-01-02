package com.korleaguer.domain;

import com.korleaguer.domain.GameDetail.GameHighlight;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import org.jspecify.annotations.Nullable;

import java.time.Instant;

/**
 * 경기 전체 하이라이트(MLB가 경기마다 올리는 2~4분 영상, 이슈 #629). 경기(gamePk)마다 한 줄이다.
 * 영상 주소가 없으면 물었는데 하이라이트가 없던 경기다. 줄이 있으면 지난 경기 채우기가 다시 묻지 않는다.
 */
@Entity
public class GameRecap {

    @Id
    private long gamePk;

    private Integer durationSec;
    private String mp4Url;
    private String hlsUrl;
    private String imageUrl;
    private Instant fetchedAt;

    protected GameRecap() {
    }

    public GameRecap(long gamePk) {
        this.gamePk = gamePk;
    }

    /** @param video 받은 하이라이트. 없으면 null(없다는 것을 남긴다) */
    public void update(@Nullable GameHighlight video, Instant fetchedAt) {
        this.durationSec = video == null ? null : video.durationSec();
        this.mp4Url = video == null ? null : video.mp4Url();
        this.hlsUrl = video == null ? null : video.hlsUrl();
        this.imageUrl = video == null ? null : video.imageUrl();
        this.fetchedAt = fetchedAt;
    }

    public long getGamePk() {
        return gamePk;
    }

    /** 틀 수 있는 영상이 있는지 */
    public boolean hasVideo() {
        return mp4Url != null || hlsUrl != null;
    }

    /** 하이라이트 모양으로. 제목은 두지 않는다(MLB 제목은 대개 이긴 팀 이야기인 영어 문장이라 화면에 쓰지 않는다) */
    public GameHighlight toHighlight() {
        return new GameHighlight(null, null, durationSec, mp4Url, hlsUrl, imageUrl);
    }
}
