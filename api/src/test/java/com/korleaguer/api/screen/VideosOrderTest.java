package com.korleaguer.api.screen;

import com.korleaguer.api.game.GameLine;

import com.korleaguer.domain.GameDetail;
import com.korleaguer.domain.Role;
import com.korleaguer.domain.SeasonType;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.OffsetDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** 영상 메뉴 목록의 순서(VideosService.order, 이슈 #516) */
class VideosOrderTest {

    private static GameLine line(long playerId, long gameId, String startKst) {
        return new GameLine(playerId, "선수" + playerId, null, Role.HITTER, gameId, OffsetDateTime.parse(startKst),
                "샌프란시스코", "SF", "LA 다저스", "LAD", true, 2, 8, "L", "Final", true, "4타수 1안타 1홈런 1타점",
                null, null, null, SeasonType.REGULAR, "SF");
    }

    private static GameDetail.GameHighlight highlight(String title) {
        return new GameDetail.GameHighlight(title, null, 30, "https://mlb-cuts-diamond.mlb.com/" + title + ".mp4",
                null, null);
    }

    @Test
    @DisplayName("최신 경기 영상부터 나오고, 같은 경기는 선수 번호 순, 한 경기 안 영상은 올라온 순서 그대로다")
    void newestGameFirstThenPlayerIdThenUploadOrder() {
        // given
        List<VideosService.Found> found = List.of(
                new VideosService.Found(line(1, 10, "2026-09-18T11:00:00+09:00"), List.of(highlight("a"))),
                new VideosService.Found(line(3, 20, "2026-09-20T10:00:00+09:00"), List.of(highlight("c"))),
                // 더블헤더 2차전처럼 같은 날 더 늦게 시작한 경기가 앞에 온다
                new VideosService.Found(line(1, 21, "2026-09-20T13:00:00+09:00"),
                        List.of(highlight("first"), highlight("second"))),
                new VideosService.Found(line(2, 20, "2026-09-20T10:00:00+09:00"), List.of(highlight("b"))));

        // when
        List<VideosResponse.Video> videos = VideosService.order(found);

        // then
        assertThat(videos).extracting(v -> v.highlight().title())
                .containsExactly("first", "second", "b", "c", "a");
        assertThat(videos.getFirst().game().gameId()).isEqualTo(21);
    }
}
