package com.korleaguer.api.season;

import static com.korleaguer.support.BaseballMath.orZero;

import com.korleaguer.domain.Pitching;
import com.korleaguer.support.BaseballMath;
import org.jspecify.annotations.Nullable;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

/**
 * 투수의 최근 폼(이슈 #592). 타자의 RecentForm과 같은 자리(시즌 중 홈 층 줄의 최근 20등판 선)에 쓰는 값이다.
 * <ul>
 *   <li>points: 이번 시즌 마지막 POINTS등판의 점, 오래된 것부터. 점마다 '그 등판까지 WINDOW등판'의 ERA+(그 단계 리그 평균 = 100,
 *       높을수록 잘함)다. 계산은 내 선수 카드 기간 ERA+(PeriodRates)와 같다: 0~300으로 가두고 무자책이면 300. 창 안 등판이 여러
 *       단계에 걸치면 단계마다 그 단계 평균으로 잰 값을 아웃 수로 가중 평균한다. 그 단계 리그 평균을 모르거나, 아웃이 없어 잴 수 없거나,
 *       한 단계에서 아웃 없이 자책만 한 창은 점을 빼서, 점이 POINTS개보다 적을 수 있다.</li>
 *   <li>era·outs: 마지막 WINDOW등판의 평균자책점과 아웃 수. 아웃이 없으면 era는 null이다.</li>
 *   <li>previousEra: 그 WINDOW등판 바로 앞 WINDOW등판의 평균자책점(화살표를 '10등판 전보다 나아지는 중인가'로 정하는 데 쓴다).
 *       등판이 2 × WINDOW보다 적거나 그 앞 등판에 아웃이 없으면 null이다.</li>
 * </ul>
 * 등판은 투구 기록이 있는 경기다. 등판이 WINDOW보다 적으면 폼이 없다(null).
 */
public record PitchingForm(List<Point> points, @Nullable Double era, int outs, @Nullable Double previousEra) {

    /** 한 점: 그 등판 날짜(미국 날짜)와 그 등판까지 WINDOW등판의 ERA+ */
    public record Point(LocalDate date, double eraPlus) {
    }

    /**
     * 등판 한 번. stage는 MLB(LeagueEnv.MLB) 또는 마이너 단계 약어(AAA 등)이고, 모르면 null이다.
     * pitching이 null인 경기(투구 기록 없음)는 세지 않는다. 같은 날 두 경기는 넘긴 순서를 따른다
     */
    public record Game(LocalDate date, @Nullable String stage, @Nullable Pitching pitching) {
    }

    /** 한 점이 덮는 등판 수 */
    static final int WINDOW = RecentForm.WINDOW;
    /** 그래프 점 수 */
    static final int POINTS = RecentForm.POINTS;

    /**
     * @param games  이번 시즌 경기(투구 기록이 없는 경기는 거른다). 순서는 상관없고 날짜로 줄 세운다
     * @param league 단계 → 그 시즌 리그 평균. 평균을 모르는 단계는 null을 돌려준다(그 단계가 든 창은 점을 뺀다)
     * @return 등판이 WINDOW보다 적으면 null
     */
    public static @Nullable PitchingForm of(List<Game> games, Function<String, @Nullable LeagueEnv> league) {
        List<Game> pitched = games.stream()
                .filter(g -> g.pitching() != null)
                .sorted(Comparator.comparing(Game::date))
                .toList();
        int n = pitched.size();
        if (n < WINDOW) {
            return null;
        }
        List<Point> points = new ArrayList<>();
        for (int end = Math.max(WINDOW, n - POINTS + 1); end <= n; end++) {
            List<Game> window = pitched.subList(end - WINDOW, end);
            Double eraPlus = eraPlus(window, league);
            if (eraPlus != null) {
                points.add(new Point(window.getLast().date(), eraPlus));
            }
        }
        List<Game> last = pitched.subList(n - WINDOW, n);
        Double previousEra = n < 2 * WINDOW ? null : era(pitched.subList(n - 2 * WINDOW, n - WINDOW));
        return new PitchingForm(List.copyOf(points), era(last), outs(last), previousEra);
    }

    /** 창의 ERA+. 단계마다 PeriodRates와 같은 계산으로 재고 아웃 수로 가중 평균한다. 한 단계라도 잴 수 없으면 null */
    private static @Nullable Double eraPlus(List<Game> window, Function<String, @Nullable LeagueEnv> league) {
        Map<String, List<Game>> byStage = new LinkedHashMap<>();
        for (Game game : window) {
            byStage.computeIfAbsent(game.stage(), k -> new ArrayList<>()).add(game);
        }
        double weighted = 0;
        int totalOuts = 0;
        for (Map.Entry<String, List<Game>> entry : byStage.entrySet()) {
            int outs = outs(entry.getValue());
            if (outs == 0) {
                // 아웃 없이 자책만 한 단계는 ERA+를 잴 수 없다. 건너뛰면 가장 나쁜 등판이 점에서 빠져 점이 좋게만 나온다
                if (entry.getValue().stream().anyMatch(g -> orZero(g.pitching().earnedRuns()) > 0)) {
                    return null;
                }
                continue;
            }
            LeagueEnv env = entry.getKey() == null ? null : league.apply(entry.getKey());
            Double value = PeriodRates.eraPlusOf(entry.getValue().stream().map(Game::pitching).toList(), env);
            if (value == null) {
                return null;
            }
            weighted += value * outs;
            totalOuts += outs;
        }
        return totalOuts == 0 ? null : BaseballMath.round(weighted / totalOuts, 1);
    }

    /** 등판들의 아웃 수(아웃을 모르는 등판은 0) */
    private static int outs(List<Game> games) {
        return games.stream().mapToInt(g -> orZero(g.pitching().pitchingOuts())).sum();
    }

    /** 등판들의 평균자책점(소수 둘째 자리). 아웃을 아는 등판의 자책점만 센다. 아웃이 없으면 null */
    private static @Nullable Double era(List<Game> games) {
        int outs = 0;
        int earnedRuns = 0;
        for (Game game : games) {
            Pitching p = game.pitching();
            if (p.pitchingOuts() != null) {
                outs += p.pitchingOuts();
                earnedRuns += orZero(p.earnedRuns());
            }
        }
        return outs == 0 ? null : BaseballMath.round(earnedRuns * 27.0 / outs, 2);
    }
}
