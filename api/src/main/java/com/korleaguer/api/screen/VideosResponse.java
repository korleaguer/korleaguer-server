package com.korleaguer.api.screen;

import com.korleaguer.api.game.GameLine;
import com.korleaguer.domain.GameDetail;

import java.util.List;

/**
 * GET /api/videos(이슈 #516). 영상(쇼츠) 메뉴에서 세로로 넘겨 보는 우리 선수 하이라이트다.
 * 메이저 경기(정규시즌·포스트시즌)에서 수집이 받아 둔 하이라이트를 지난 시즌(2019 시즌부터, 이슈 #594)까지 모두 담는다. season은 지금
 * 시즌이다. 순서는 장면 종류(VideoScene) 순이고, 시즌 중에는 이번 시즌 영상을 경기 날짜순(늦은 날부터)으로 먼저 두고 지난 시즌을
 * 뒤에 잇는다(VideosService.order, 이슈 #566). 영상을 끄면(korleaguer.videos.enabled=false) 빈 목록이다.
 */
public record VideosResponse(int season, List<Video> videos) {

    /**
     * 영상 하나. game은 그 선수의 그 경기 한 줄(선수 이름·사진, 상대, 점수, 한 줄 기록)이고, 영상 아래 정보판에 쓴다.
     * highlight는 경기 상세(GET /api/players/{id}/games/{gamePk})의 하이라이트와 같은 모양이다(한국어 제목은 번역이 있을 때만).
     * scene은 제목으로 나눈 장면 종류다(VideoScene)
     */
    public record Video(GameLine game, GameDetail.GameHighlight highlight, VideoScene scene) {

        /** 제목으로 장면 종류를 붙인 영상 */
        static Video of(GameLine game, GameDetail.GameHighlight highlight) {
            return new Video(game, highlight, VideoScene.of(highlight.titleKo(), highlight.title()));
        }
    }
}
