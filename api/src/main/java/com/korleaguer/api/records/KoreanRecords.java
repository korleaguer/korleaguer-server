package com.korleaguer.api.records;

import static com.korleaguer.support.BaseballMath.orZero;

import com.korleaguer.api.game.GameLine;

import com.korleaguer.domain.KoreanMlbSeason;
import com.korleaguer.domain.PlayerSeasonMetric;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

/**
 * 한국인 메이저리거 역대 기록 계산(GET /api/records, 이슈 #177). DB를 모르는 순수 계산이라 따로 시험한다.
 * 통산 값은 저장한 MLB 시즌별 기록(yearByYear)의 합이고, 현역의 이번 시즌은 경기 기록 합과 견줘 큰 값을 쓴다.
 * 이번 시즌 '넘은 선배'는 지난 시즌까지의 합에 이번 시즌 경기별 기록(우리가 받은 메이저 정규시즌 경기)을 차례로 더하며 찾는다.
 */
final class KoreanRecords {

    private KoreanRecords() {
    }

    /**
     * 순위를 매기는 기록. singleSeason이면 한 시즌 최다도 낸다. 화제 문구(GameBuzz)도 이 key·unit·badge를 쓴다.
     * 선언 순서가 화면 순서다: 순위표 묶음은 이 순서로 나가고, 같은 날 넘은 기록도 이 순서(ordinal)로 정렬한다.
     * 순서를 바꾸면 /records 화면의 순서가 바뀐다.
     */
    enum Stat {
        HITS("hits", "안타", "개", true, PlayerSeasonMetric.Group.HITTING, true, KoreanMlbSeason.Counts::hits),
        HOME_RUNS("homeRuns", "홈런", "개", true, PlayerSeasonMetric.Group.HITTING, true,
                KoreanMlbSeason.Counts::homeRuns),
        GAMES("games", "경기", "경기", false, PlayerSeasonMetric.Group.HITTING, false, KoreanMlbSeason.Counts::games),
        STOLEN_BASES("stolenBases", "도루", "개", true, PlayerSeasonMetric.Group.HITTING, true,
                KoreanMlbSeason.Counts::stolenBases),
        RBI("rbi", "타점", "개", true, PlayerSeasonMetric.Group.HITTING, false, KoreanMlbSeason.Counts::rbi),
        WINS("wins", "승", "승", true, PlayerSeasonMetric.Group.PITCHING, true, KoreanMlbSeason.Counts::wins),
        STRIKEOUTS("strikeouts", "탈삼진", "개", true, PlayerSeasonMetric.Group.PITCHING, true,
                KoreanMlbSeason.Counts::strikeouts),
        SAVES("saves", "세이브", "세이브", true, PlayerSeasonMetric.Group.PITCHING, true, KoreanMlbSeason.Counts::saves);

        final String key;
        /** 화면 이름이자 순위표에서 숫자 뒤에 붙이는 말(336안타, 124승) */
        final String label;
        /** 넘은 기록 문구에서만 숫자 뒤에 붙이는 말. label과 다를 수 있다(홈런은 "14개") */
        final String unit;
        /** 웹 카드에 같은 이름(key)의 활약 배지가 있는지 */
        final boolean badge;
        final PlayerSeasonMetric.Group group;
        final boolean singleSeason;
        private final Function<KoreanMlbSeason.Counts, Integer> value;

        Stat(String key, String label, String unit, boolean badge, PlayerSeasonMetric.Group group,
             boolean singleSeason, Function<KoreanMlbSeason.Counts, Integer> value) {
            this.key = key;
            this.label = label;
            this.unit = unit;
            this.badge = badge;
            this.group = group;
            this.singleSeason = singleSeason;
            this.value = value;
        }

        static Stat valueOfKey(String key) {
            for (Stat stat : values()) {
                if (stat.key.equals(key)) {
                    return stat;
                }
            }
            throw new IllegalArgumentException(key);
        }

        int of(KoreanMlbSeason.Counts counts) {
            return counts == null ? 0 : orZero(value.apply(counts));
        }
    }

    /** 선수 한 명. playerId·photoUrl은 명단 선수만, active는 지금 명단 선수 중 국내로 돌아가지 않은 선수 */
    record Person(long mlbId, Long playerId, String nameKo, String photoUrl, PlayerSeasonMetric.Group group,
                  boolean active) {
    }

    /** 저장한 MLB 시즌 한 줄 */
    record SeasonLine(int season, KoreanMlbSeason.Counts counts) {
    }

    /** 이번 시즌 경기 한 줄(경기 번호, 한국 날짜, 그 경기 개수 기록) */
    record GameLine(long gameId, LocalDate dateKst, KoreanMlbSeason.Counts counts) {
    }

    /**
     * @param seasons     MLB 번호 → 시즌 줄(그 선수 묶음 것만)
     * @param seasonGames MLB 번호 → 이번 시즌 경기(오래된 것부터). 현역만 있으면 된다
     */
    static Tables build(int season, List<Person> people,
                                 Map<Long, List<SeasonLine>> savedSeasons, Map<Long, List<GameLine>> seasonGames) {
        Map<Long, List<SeasonLine>> seasons = withSeasonGames(season, savedSeasons, seasonGames);
        Map<Long, Map<Stat, Integer>> totals = new HashMap<>();
        for (Person person : people) {
            Map<Stat, Integer> byStat = new EnumMap<>(Stat.class);
            for (Stat stat : Stat.values()) {
                byStat.put(stat, seasons.getOrDefault(person.mlbId(), List.of()).stream()
                        .mapToInt(line -> stat.of(line.counts())).sum());
            }
            totals.put(person.mlbId(), byStat);
        }

        List<RecordCategory> categories = new ArrayList<>();
        Map<Stat, List<RecordLeader>> leadersByStat = new EnumMap<>(Stat.class);
        for (Stat stat : Stat.values()) {
            List<RecordLeader> leaders = leaders(stat, people, seasons, totals);
            leadersByStat.put(stat, leaders);
            categories.add(new RecordCategory(stat.key, stat.label, stat.group.name(), stat.label, leaders));
        }

        List<RecordNext> next = new ArrayList<>();
        for (Person person : people) {
            if (!person.active()) {
                continue;
            }
            for (Stat stat : Stat.values()) {
                if (stat.group != person.group()) {
                    continue;
                }
                RecordNext one = next(stat, person, leadersByStat.get(stat), totals);
                if (one != null) {
                    next.add(one);
                }
            }
        }
        next.sort(Comparator.comparingDouble((RecordNext n) -> (double) n.toPass() / n.targetValue())
                .thenComparingInt(RecordNext::toPass));

        List<RecordPassed> passed = passed(season, people, seasons, seasonGames, totals);

        List<RecordBest> best = new ArrayList<>();
        for (Stat stat : Stat.values()) {
            if (stat.singleSeason) {
                best.add(new RecordBest(stat.key, stat.label, stat.group.name(), stat.label,
                        singleSeason(stat, people, seasons)));
            }
        }
        return new Tables(categories, next, passed, best);
    }

    /**
     * 역대 기록 표 넷(응답 RecordsResponse가 그대로 품는다). 계산은 응답 타입을 모르고, 응답은 RecordsService가 만든다.
     *
     * @param categories   기록별 통산 순위
     * @param next         넘을 기록(넘기까지 남은 수가 적은 순)
     * @param passed       올해 넘은 기록
     * @param singleSeason 한 시즌 최다
     */
    record Tables(List<RecordCategory> categories, List<RecordNext> next, List<RecordPassed> passed,
                  List<RecordBest> singleSeason) {
    }

    /**
     * 이번 시즌 줄을 경기 기록으로 채운다. yearByYear는 하루 한 번 받아 그날 경기가 늦게 들어가므로, 기록마다 저장한 줄과
     * 경기 기록 합 중 큰 값을 쓴다(경기 기록에 빠진 출전이 있어도 줄지 않게). 그래서 순위·다음 선배·넘은 선배가 같은 시점이다.
     */
    private static Map<Long, List<SeasonLine>> withSeasonGames(int season, Map<Long, List<SeasonLine>> saved,
                                                               Map<Long, List<GameLine>> seasonGames) {
        Map<Long, List<SeasonLine>> result = new HashMap<>(saved);
        seasonGames.forEach((mlbId, games) -> {
            if (games.isEmpty()) {
                return;
            }
            List<SeasonLine> lines = new ArrayList<>(saved.getOrDefault(mlbId, List.of()));
            KoreanMlbSeason.Counts stored = lines.stream().filter(l -> l.season() == season)
                    .map(SeasonLine::counts).findFirst().orElse(null);
            lines.removeIf(l -> l.season() == season);
            Map<Stat, Integer> merged = new EnumMap<>(Stat.class);
            for (Stat stat : Stat.values()) {
                int fromGames = games.stream().mapToInt(g -> stat.of(g.counts())).sum();
                merged.put(stat, Math.max(stat.of(stored), fromGames));
            }
            lines.add(new SeasonLine(season, new KoreanMlbSeason.Counts(merged.get(Stat.GAMES), merged.get(Stat.HITS),
                    merged.get(Stat.HOME_RUNS), merged.get(Stat.RBI), merged.get(Stat.STOLEN_BASES),
                    merged.get(Stat.WINS), merged.get(Stat.SAVES), merged.get(Stat.STRIKEOUTS))));
            result.put(mlbId, lines);
        });
        return result;
    }

    /** 통산 순위(값 0은 뺀다). 같은 값이면 먼저 데뷔한 선수가 앞이고 등수는 같다 */
    private static List<RecordLeader> leaders(Stat stat, List<Person> people,
                                                        Map<Long, List<SeasonLine>> seasons,
                                                        Map<Long, Map<Stat, Integer>> totals) {
        record Row(Person person, int value, int first, int last) {
        }
        List<Row> rows = new ArrayList<>();
        for (Person person : people) {
            int value = totals.get(person.mlbId()).get(stat);
            if (person.group() != stat.group || value <= 0) {
                continue;
            }
            List<SeasonLine> lines = seasons.getOrDefault(person.mlbId(), List.of());
            int first = lines.stream().mapToInt(SeasonLine::season).min().orElse(0);
            int last = lines.stream().mapToInt(SeasonLine::season).max().orElse(0);
            rows.add(new Row(person, value, first, last));
        }
        rows.sort(Comparator.comparingInt(Row::value).reversed().thenComparingInt(Row::first));
        List<RecordLeader> result = new ArrayList<>();
        int rank = 0;
        for (int i = 0; i < rows.size(); i++) {
            Row row = rows.get(i);
            if (i == 0 || row.value() != rows.get(i - 1).value()) {
                rank = i + 1;
            }
            Person p = row.person();
            result.add(new RecordLeader(rank, p.playerId(), p.mlbId(), p.nameKo(), p.photoUrl(), row.value(),
                    row.first(), row.last(), p.active()));
        }
        return result;
    }

    /** 바로 위 선수(값이 더 큰 선수 중 가장 작은 값, 같은 값이면 순위표에서 앞선 선수). 0이거나 1위면 없음 */
    private static RecordNext next(Stat stat, Person person, List<RecordLeader> leaders,
                                             Map<Long, Map<Stat, Integer>> totals) {
        int mine = totals.get(person.mlbId()).get(stat);
        if (mine <= 0) {
            return null;
        }
        RecordLeader me = leaders.stream().filter(l -> l.mlbId() == person.mlbId()).findFirst().orElse(null);
        RecordLeader target = null;
        for (RecordLeader leader : leaders) {
            if (leader.value() > mine && (target == null || leader.value() < target.value())) {
                target = leader;
            }
        }
        if (me == null || target == null) {
            return null;
        }
        return new RecordNext(person.playerId(), person.mlbId(), person.nameKo(), person.photoUrl(), stat.key,
                stat.label, stat.label, mine, me.rank(), target.nameKo(), target.value(), target.active(),
                target.value() - mine + 1, target.rank());
    }

    /**
     * 이번 시즌 넘은 선배: 현역 선수의 지난 시즌까지 합에서 시작해 이번 시즌 경기를 차례로 더하며,
     * 현역이 아닌 같은 묶음 선수의 통산 값(0보다 큰)을 처음 넘은 경기를 찾는다. 최근 것부터, 같은 날이면 기록 순서대로.
     */
    private static List<RecordPassed> passed(int season, List<Person> people,
                                                       Map<Long, List<SeasonLine>> seasons,
                                                       Map<Long, List<GameLine>> seasonGames,
                                                       Map<Long, Map<Stat, Integer>> totals) {
        List<RecordPassed> result = new ArrayList<>();
        for (Person person : people) {
            List<GameLine> games = seasonGames.getOrDefault(person.mlbId(), List.of());
            if (!person.active() || games.isEmpty()) {
                continue;
            }
            for (Stat stat : Stat.values()) {
                if (stat.group != person.group()) {
                    continue;
                }
                int cumulative = seasons.getOrDefault(person.mlbId(), List.of()).stream()
                        .filter(line -> line.season() < season)
                        .mapToInt(line -> stat.of(line.counts()))
                        .sum();
                for (GameLine game : games) {
                    int after = cumulative + stat.of(game.counts());
                    for (Person senior : people) {
                        if (senior.active() || senior.group() != person.group()) {
                            continue;
                        }
                        int value = totals.get(senior.mlbId()).get(stat);
                        if (value > 0 && cumulative <= value && value < after) {
                            result.add(new RecordPassed(person.playerId(), person.mlbId(), person.nameKo(),
                                    person.photoUrl(), stat.key, stat.label, stat.label, game.gameId(), game.dateKst(),
                                    senior.nameKo(), value));
                        }
                    }
                    cumulative = after;
                }
            }
        }
        result.sort(Comparator.comparing(RecordPassed::dateKst).reversed()
                .thenComparingInt(p -> Stat.valueOfKey(p.category()).ordinal())
                .thenComparing(Comparator.comparingInt(RecordPassed::passedValue).reversed()));
        return result;
    }

    /** 한 시즌 최다 10위까지(10위와 같은 값이면 함께) */
    private static List<RecordSeasonRow> singleSeason(Stat stat, List<Person> people,
                                                                Map<Long, List<SeasonLine>> seasons) {
        record Row(Person person, int season, int value) {
        }
        List<Row> rows = new ArrayList<>();
        for (Person person : people) {
            if (person.group() != stat.group) {
                continue;
            }
            for (SeasonLine line : seasons.getOrDefault(person.mlbId(), List.of())) {
                int value = stat.of(line.counts());
                if (value > 0) {
                    rows.add(new Row(person, line.season(), value));
                }
            }
        }
        rows.sort(Comparator.comparingInt(Row::value).reversed().thenComparingInt(Row::season));
        List<RecordSeasonRow> result = new ArrayList<>();
        int rank = 0;
        for (int i = 0; i < rows.size(); i++) {
            Row row = rows.get(i);
            if (i == 0 || row.value() != rows.get(i - 1).value()) {
                rank = i + 1;
            }
            if (rank > 10) {
                break;
            }
            Person p = row.person();
            result.add(new RecordSeasonRow(rank, p.playerId(), p.mlbId(), p.nameKo(), row.season(),
                    row.value(), p.active()));
        }
        return result;
    }
}
