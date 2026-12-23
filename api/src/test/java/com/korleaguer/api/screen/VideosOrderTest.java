package com.korleaguer.api.screen;

import com.korleaguer.api.game.GameLine;

import com.korleaguer.domain.GameDetail;
import com.korleaguer.domain.Role;
import com.korleaguer.domain.SeasonType;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.time.OffsetDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** 영상 메뉴 목록의 순서(VideosService.flatten·order, 이슈 #516·#566)와 장면 종류(VideoScene) */
class VideosOrderTest {

    private static GameLine line(long playerId, long gameId, String startKst) {
        return new GameLine(playerId, "선수" + playerId, null, Role.HITTER, gameId, OffsetDateTime.parse(startKst),
                "샌프란시스코", "SF", "LA 다저스", "LAD", true, 2, 8, "L", "Final", true, "4타수 1안타 1홈런 1타점",
                null, null, null, SeasonType.REGULAR, "SF", false);
    }

    private static GameDetail.GameHighlight highlight(String titleKo) {
        return new GameDetail.GameHighlight("clip " + titleKo, titleKo, 30,
                "https://mlb-cuts-diamond.mlb.com/" + titleKo + ".mp4", null, null);
    }

    private static VideosResponse.Video video(GameLine game, String titleKo) {
        return VideosResponse.Video.of(game, highlight(titleKo));
    }

    private static List<String> titles(List<VideosResponse.Video> videos) {
        return videos.stream().map(v -> v.highlight().titleKo()).toList();
    }

    @Test
    @DisplayName("펼칠 때는 최신 경기 영상부터, 같은 경기는 선수 번호 순, 한 경기 안 영상은 올라온 순서 그대로다")
    void flattenIsNewestGameFirstThenPlayerIdThenUploadOrder() {
        // given
        List<VideosService.Found> found = List.of(
                new VideosService.Found(line(1, 10, "2026-09-18T11:00:00+09:00"), List.of(highlight("a"))),
                new VideosService.Found(line(3, 20, "2026-09-20T10:00:00+09:00"), List.of(highlight("c"))),
                // 더블헤더 2차전처럼 같은 날 더 늦게 시작한 경기가 앞에 온다
                new VideosService.Found(line(1, 21, "2026-09-20T13:00:00+09:00"),
                        List.of(highlight("first"), highlight("second"))),
                new VideosService.Found(line(2, 20, "2026-09-20T10:00:00+09:00"), List.of(highlight("b"))));

        // when
        List<VideosResponse.Video> videos = VideosService.flatten(found);

        // then
        assertThat(titles(videos)).containsExactly("first", "second", "b", "c", "a");
        assertThat(videos.getFirst().game().gameId()).isEqualTo(21);
    }

    @Test
    @DisplayName("비시즌에는 끝내기, 홈런, 안타, 수비, 땅볼, ABS 순이고 같은 종류는 최신 경기부터다")
    void offSeasonOrdersBySceneThenNewestGame() {
        // given
        List<VideosResponse.Video> flat = List.of(
                video(line(1, 6, "2026-09-26T10:00:00+09:00"), "ABS 챌린지로 스트라이크 1 번복"),
                video(line(1, 5, "2026-09-25T10:00:00+09:00"), "타점 땅볼 아웃"),
                video(line(1, 4, "2026-09-24T10:00:00+09:00"), "슬라이딩 캐치"),
                video(line(1, 3, "2026-09-23T10:00:00+09:00"), "적시타"),
                video(line(1, 2, "2026-09-22T10:00:00+09:00"), "솔로 홈런 (시즌 10호)"),
                video(line(1, 1, "2026-09-21T10:00:00+09:00"), "솔로 홈런 (시즌 9호)"),
                video(line(2, 0, "2026-08-27T10:00:00+09:00"), "끝내기 안타"));

        // when
        List<VideosResponse.Video> videos = VideosService.order(flat, 2026, false);

        // then
        assertThat(titles(videos)).containsExactly("끝내기 안타", "솔로 홈런 (시즌 10호)", "솔로 홈런 (시즌 9호)", "적시타",
                "슬라이딩 캐치", "타점 땅볼 아웃", "ABS 챌린지로 스트라이크 1 번복");
        assertThat(videos).extracting(VideosResponse.Video::scene).containsExactly(VideoScene.WALK_OFF,
                VideoScene.HOME_RUN, VideoScene.HOME_RUN, VideoScene.HIT, VideoScene.FIELDING, VideoScene.OUT,
                VideoScene.CHALLENGE);
    }

    @Test
    @DisplayName("한 경기의 나머지 영상은 수비 뒤 땅볼 앞으로 가고, 장면이 가장 앞인 영상이 그 경기 자리에 선다")
    void otherVideosOfAGameGoBetweenFieldingAndOuts() {
        // given
        GameLine homerGame = line(1, 2, "2026-06-18T10:00:00+09:00");
        GameLine catchGame = line(1, 1, "2026-06-10T10:00:00+09:00");
        List<VideosResponse.Video> flat = List.of(
                video(homerGame, "희생플라이"), // 먼저 올라왔지만 같은 경기에 홈런이 있다
                video(homerGame, "솔로 홈런 (시즌 4호)"),
                video(homerGame, "2타점 적시타"),
                video(homerGame, "ABS 챌린지 끝에 스트라이크 1 유지"),
                video(catchGame, "러닝 캐치"),
                video(catchGame, "타점 땅볼 아웃"));

        // when
        List<VideosResponse.Video> videos = VideosService.order(flat, 2026, false);

        // then
        assertThat(titles(videos)).containsExactly(
                "솔로 홈런 (시즌 4호)", // 경기 대표: 홈런 자리
                "러닝 캐치", // 경기 대표: 수비 자리
                "2타점 적시타", // 나머지 영상 가운데 안타·수비 쪽: 수비 뒤
                "희생플라이", "타점 땅볼 아웃", // 나머지 영상 가운데 땅볼 쪽: 땅볼 자리 뒤, 최신 경기부터
                "ABS 챌린지 끝에 스트라이크 1 유지");
    }

    @Test
    @DisplayName("시즌 중에는 늦은 날 영상이 먼저이고 같은 날 안에서만 장면 순이다")
    void inSeasonOrdersByDayThenScene() {
        // given
        List<VideosResponse.Video> flat = List.of(
                video(line(1, 3, "2026-05-16T11:00:00+09:00"), "슬라이딩 캐치"),
                video(line(2, 4, "2026-05-16T08:00:00+09:00"), "투런 홈런"),
                video(line(1, 2, "2026-05-15T11:00:00+09:00"), "끝내기 안타"));

        // when
        List<VideosResponse.Video> inSeason = VideosService.order(flat, 2026, true);
        List<VideosResponse.Video> offSeason = VideosService.order(flat, 2026, false);

        // then
        assertThat(titles(inSeason)).containsExactly("투런 홈런", "슬라이딩 캐치", "끝내기 안타");
        assertThat(titles(offSeason)).containsExactly("끝내기 안타", "투런 홈런", "슬라이딩 캐치");
    }

    @Test
    @DisplayName("시즌 중에는 이번 시즌 영상을 날짜순으로 먼저 두고 지난 시즌 영상을 장면 순으로 뒤에 잇는다")
    void inSeasonPutsPastSeasonsAfterThisSeason() {
        // given
        List<VideosResponse.Video> flat = List.of(
                video(line(1, 5, "2027-03-26T05:00:00+09:00"), "타점 땅볼 아웃"),
                video(line(1, 4, "2027-03-25T09:00:00+09:00"), "슬라이딩 캐치"),
                video(line(1, 3, "2026-09-27T10:00:00+09:00"), "적시타"),
                video(line(2, 2, "2025-05-15T11:00:00+09:00"), "투런 홈런"),
                video(line(2, 1, "2021-07-01T11:00:00+09:00"), "끝내기 안타"));

        // when
        List<VideosResponse.Video> videos = VideosService.order(flat, 2027, true);

        // then
        assertThat(titles(videos)).containsExactly("타점 땅볼 아웃", "슬라이딩 캐치", "끝내기 안타", "투런 홈런", "적시타");
    }

    @Test
    @DisplayName("비시즌에는 지난 시즌 영상도 이번 시즌과 섞어 장면 순으로 둔다")
    void offSeasonMixesSeasonsByScene() {
        // given
        List<VideosResponse.Video> flat = List.of(
                video(line(1, 3, "2026-09-27T10:00:00+09:00"), "적시타"),
                video(line(2, 2, "2026-05-15T11:00:00+09:00"), "투런 홈런"),
                video(line(2, 1, "2021-07-01T11:00:00+09:00"), "솔로 홈런"));

        // when
        List<VideosResponse.Video> videos = VideosService.order(flat, 2026, false);

        // then
        assertThat(titles(videos)).containsExactly("투런 홈런", "솔로 홈런", "적시타");
    }

    @ParameterizedTest(name = "{0} → {1}")
    @CsvSource({
            "끝내기 안타, WALK_OFF",
            "필드 뷰: 끝내기, WALK_OFF",
            "2타점 인사이드 더 파크 홈런 (시즌 3호), HOME_RUN",
            "로키스 챌린지 후 안타, CHALLENGE",
            "ABS 챌린지 끝에 이정후 삼진, CHALLENGE",
            "타점 땅볼 아웃, OUT",
            "희생플라이, OUT",
            "무보살 병살타, OUT",
            "역전 번트 안타, HIT",
            "타점 볼넷, HIT",
            "2루 도루, HIT",
            "2루 도루 실패, OUT",
            "도루 저지, OUT",
            "홈런 강탈 캐치, FIELDING",
            "몸에 맞는 공으로 출루, FIELDING",
            "김혜성의 볼넷으로 테오스카 에르난데스 득점, FIELDING",
            "환상적인 백핸드 캐치, FIELDING",
    })
    @DisplayName("한국어 제목의 낱말로 장면 종류를 나눈다")
    void sceneFromKoreanTitle(String titleKo, VideoScene expected) {
        // when // then
        assertThat(VideoScene.of(titleKo, "ignored")).isEqualTo(expected);
    }

    @ParameterizedTest(name = "{0} → {1}")
    @CsvSource({
            "Ha-Seong Kim's walk-off single, WALK_OFF",
            "Jung Hoo Lee's solo homer (10), HOME_RUN",
            "Devers and Lee go back-to-back in the 5th, HOME_RUN",
            "ABS challenge overturns strike, CHALLENGE",
            "Ha-Seong Kim's RBI groundout, OUT",
            "Braves turn two in the 5th inning, OUT",
            "Ha-Seong Kim's go-ahead bunt single, HIT",
            "Jung Hoo Lee extends hitting streak to 18 games, HIT",
            "Jung Hoo Lee's sliding catch, FIELDING",
            "Lee robs a homer at the wall, FIELDING",
            "Song hit by pitch, FIELDING",
            "Back-to-back doubles in the 3rd, HIT",
            "Lee caught stealing second, OUT",
    })
    @DisplayName("한국어 제목이 아직 없으면 영어 제목으로 나눈다")
    void sceneFromEnglishTitleWhenNoKorean(String title, VideoScene expected) {
        // when // then
        assertThat(VideoScene.of(null, title)).isEqualTo(expected);
    }
}
