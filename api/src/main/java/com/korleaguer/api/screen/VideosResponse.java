package com.korleaguer.api.screen;

import com.korleaguer.api.game.GameLine;
import com.korleaguer.domain.GameDetail;

import java.util.List;

/**
 * GET /api/videos(이슈 #516). 영상(쇼츠) 메뉴에서 세로로 넘겨 보는 우리 선수 하이라이트다.
 * 그 시즌 메이저 경기(정규시즌·포스트시즌)에서 수집이 받아 둔 하이라이트를 모두 담는다. 최신 경기부터이고, 같은 경기는 선수 번호 순,
 * 한 선수 한 경기 안에서는 MLB에 올라온 순서다. 영상을 끄면(korleaguer.videos.enabled=false) 빈 목록이다.
 */
public record VideosResponse(int season, List<Video> videos) {

    /**
     * 영상 하나. game은 그 선수의 그 경기 한 줄(선수 이름·사진, 상대, 점수, 한 줄 기록)이고, 영상 아래 정보판에 쓴다.
     * highlight는 경기 상세(GET /api/players/{id}/games/{gamePk})의 하이라이트와 같은 모양이다(한국어 제목은 번역이 있을 때만)
     */
    public record Video(GameLine game, GameDetail.GameHighlight highlight) {
    }
}
