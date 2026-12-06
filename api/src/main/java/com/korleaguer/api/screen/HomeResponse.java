package com.korleaguer.api.screen;

import com.korleaguer.api.article.PostingSummary;
import com.korleaguer.api.offseason.OffSeason;
import com.korleaguer.api.offseason.WinterMoves;
import com.korleaguer.api.season.HitterSeason;
import com.korleaguer.api.season.PitcherSeason;
import com.korleaguer.api.season.RankingMinimums;
import io.swagger.v3.oas.annotations.media.Schema;
import org.jspecify.annotations.Nullable;

import java.time.Instant;
import java.util.List;

/**
 * GET /api/home. hitters는 순위 기준(ranking)을 채운 선수 먼저 타율 순, 그다음 못 채운 선수 타율 순이다.
 * pitchers도 같은 식으로 평균자책점 순이다. 둘 다 메이저 정규시즌 기록이다.
 * minorHitters·minorPitchers는 같은 시즌 마이너 경기별 기록을 더한 마이너 성적(levelKo에 단계), 마이너 경기 많은 순이다.
 * offseason은 비시즌일 때만 있고(다음 개막일 등, OffSeason), 시즌 중이면 null이다.
 * posting도 비시즌일 때만 있다(이번 겨울 KBO 포스팅 선수·지난 포스팅 기록·관련 기사 제목, PostingSummary).
 * moves도 비시즌일 때만 있다(이번 겨울 이적 소식: 선수마다 최근 소식과 창에 보일 소식, WinterMoves, 이슈 #504).
 * 최근 소식이 있는 선수가 없으면 players가 빈 목록이다. 읽지 못했으면 null이다.
 * statsAvailable은 늘 true다(MLB 공식 API는 경기별 선수 기록을 늘 준다). 웹 호환 때문에 남겨 둔다.
 */
public record HomeResponse(
        @Schema(allowableValues = {"sample", "mlb"}) String dataMode,
        boolean statsAvailable,
        int season,
        Instant generatedAt,
        RecentGames recent,
        @Nullable RankingMinimums ranking,
        List<HitterSeason> hitters,
        List<PitcherSeason> pitchers,
        List<HitterSeason> minorHitters,
        List<PitcherSeason> minorPitchers,
        @Nullable OffSeason offseason,
        @Nullable PostingSummary posting,
        @Nullable WinterMoves moves) {
}
