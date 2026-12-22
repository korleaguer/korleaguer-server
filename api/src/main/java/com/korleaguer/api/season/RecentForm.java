package com.korleaguer.api.season;

import static com.korleaguer.support.BaseballMath.orZero;

import com.korleaguer.domain.Batting;
import com.korleaguer.support.BaseballMath;
import org.jspecify.annotations.Nullable;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

/**
 * 타자의 최근 폼(이슈 #570). 시즌 중 홈 층 줄 오른쪽에 '최근 20경기 타격' 작은 그래프와 'OPS .670 ▲'를 그리는 값이다
 * (웹 UX-DIRECTION §4 12-13 줄).
 * <ul>
 *   <li>points: 이번 시즌 마지막 POINTS경기의 점, 오래된 것부터. 점마다 '그 경기까지 WINDOW경기'의 wRC+(그 단계 리그 평균 = 100)다.
 *       계산은 내 선수 카드 기간 wRC+(PeriodRates)와 같다: 0~300으로 가두고 구장 보정은 없다. 창 안 경기가 여러 단계(메이저·
 *       트리플A 등)에 걸치면 단계마다 그 단계 평균으로 잰 값을 타석 수로 가중 평균한다(여러 단계를 한 평균에 견주지 않는다).
 *       그 단계 리그 평균을 모르거나 타석이 없어 잴 수 없는 창은 점을 빼서, 점이 POINTS개보다 적을 수 있다.</li>
 *   <li>ops·plateAppearances: 마지막 WINDOW경기의 OPS와 타석.</li>
 *   <li>previousOps: 그 WINDOW경기 바로 앞 WINDOW경기의 OPS(화살표를 '10경기 전보다 오르는 중인가'로 정하는 데 쓴다).
 *       경기가 2 × WINDOW보다 적으면 null이다.</li>
 * </ul>
 * 경기는 타격 기록이 있는 경기(대주자·대수비로 나와 타석이 없던 경기 포함)다. 경기가 WINDOW보다 적으면 폼이 없다(null).
 */
public record RecentForm(List<Point> points, @Nullable Double ops, int plateAppearances, @Nullable Double previousOps) {

    /** 한 점: 그 경기 날짜(미국 날짜)와 그 경기까지 WINDOW경기의 wRC+ */
    public record Point(LocalDate date, double wrcPlus) {
    }

    /**
     * 경기 한 번. stage는 MLB(LeagueEnv.MLB) 또는 마이너 단계 약어(AAA 등)이고, 모르면 null이다.
     * batting이 null인 경기(타격 기록 없음)는 세지 않는다. 같은 날 두 경기(더블헤더)는 넘긴 순서를 따른다
     */
    public record Game(LocalDate date, @Nullable String stage, @Nullable Batting batting) {
    }

    /** 한 점이 덮는 경기 수 */
    static final int WINDOW = 10;
    /** 그래프 점 수 */
    static final int POINTS = 20;

    /**
     * @param games  이번 시즌 경기(타격 기록이 없는 경기는 거른다). 순서는 상관없고 날짜로 줄 세운다
     * @param league 단계 → 그 시즌 리그 평균. 평균을 모르는 단계는 null을 돌려준다(그 단계가 든 창은 점을 뺀다)
     * @return 경기가 WINDOW보다 적으면 null
     */
    public static @Nullable RecentForm of(List<Game> games, Function<String, @Nullable LeagueEnv> league) {
        List<Game> batted = games.stream()
                .filter(g -> g.batting() != null)
                .sorted(java.util.Comparator.comparing(Game::date))
                .toList();
        int n = batted.size();
        if (n < WINDOW) {
            return null;
        }
        List<Point> points = new ArrayList<>();
        for (int end = Math.max(WINDOW, n - POINTS + 1); end <= n; end++) {
            List<Game> window = batted.subList(end - WINDOW, end);
            Double wrcPlus = wrcPlus(window, league);
            if (wrcPlus != null) {
                points.add(new Point(window.getLast().date(), wrcPlus));
            }
        }
        List<Game> last = batted.subList(n - WINDOW, n);
        Double previousOps = n < 2 * WINDOW ? null : ops(batted.subList(n - 2 * WINDOW, n - WINDOW));
        int plateAppearances = last.stream().mapToInt(g -> g.batting().plateAppearancesOrComputed()).sum();
        return new RecentForm(List.copyOf(points), ops(last), plateAppearances, previousOps);
    }

    /** 창의 wRC+. 단계마다 PeriodRates와 같은 계산으로 재고 타석 수로 가중 평균한다. 한 단계라도 잴 수 없으면 null */
    private static @Nullable Double wrcPlus(List<Game> window, Function<String, @Nullable LeagueEnv> league) {
        Map<String, List<Batting>> byStage = new LinkedHashMap<>();
        for (Game game : window) {
            byStage.computeIfAbsent(game.stage(), k -> new ArrayList<>()).add(game.batting());
        }
        double weighted = 0;
        int totalPa = 0;
        for (Map.Entry<String, List<Batting>> entry : byStage.entrySet()) {
            int pa = entry.getValue().stream().mapToInt(Batting::plateAppearancesOrComputed).sum();
            if (pa == 0) {
                continue;
            }
            LeagueEnv env = entry.getKey() == null ? null : league.apply(entry.getKey());
            Double value = PeriodRates.wrcPlusOf(entry.getValue(), env);
            if (value == null) {
                return null;
            }
            weighted += value * pa;
            totalPa += pa;
        }
        return totalPa == 0 ? null : BaseballMath.round(weighted / totalPa, 1);
    }

    /** 경기들의 OPS(소수 셋째 자리). 타수·볼넷 등이 없어 낼 수 없으면 null */
    private static @Nullable Double ops(List<Game> games) {
        int hits = 0;
        int walks = 0;
        int hitByPitch = 0;
        int atBats = 0;
        int sacFlies = 0;
        int totalBases = 0;
        for (Game game : games) {
            Batting b = game.batting();
            hits += orZero(b.hits());
            walks += orZero(b.walks());
            hitByPitch += orZero(b.hitByPitch());
            atBats += orZero(b.atBats());
            sacFlies += orZero(b.sacFlies());
            totalBases += b.totalBasesOrComputed();
        }
        return BaseballMath.ops(hits, walks, hitByPitch, atBats, sacFlies, totalBases);
    }
}
