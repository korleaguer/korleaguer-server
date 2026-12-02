package com.korleaguer.ingest;

import static com.korleaguer.client.MlbSeasonSplit.sum;

import com.korleaguer.client.MlbApiException;
import com.korleaguer.client.MlbBlockedException;
import com.korleaguer.client.MlbClient;
import com.korleaguer.client.MlbSeasonSplit;
import com.korleaguer.config.KoreanMlbProperties;
import com.korleaguer.domain.KoreanMlbSeason;
import com.korleaguer.domain.KoreanMlbSeasonRepository;
import com.korleaguer.domain.MlbAsk;
import com.korleaguer.domain.MlbAskRepository;
import com.korleaguer.domain.Player;
import com.korleaguer.domain.PlayerRepository;
import com.korleaguer.domain.PlayerSeasonMetric;
import com.korleaguer.domain.Role;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * 한국인 메이저리거 역대 기록(기록 탭, 이슈 #177)에 쓰는 시즌별 개수 기록을 받는다. 따라잡기(IngestService.catchUp)의 맨 뒤 단계다.
 * <ul>
 *   <li>대상: 지금 명단(baseball.yml) 중 MLB 번호가 있는 선수 + korean-mlb.yml의 명단 밖 선수(은퇴·국내 복귀). 번호가 겹치면 한 번만.</li>
 *   <li>명단 선수는 하루(UTC 날짜)에 한 번 yearByYear 1번(지금 시즌 기록이 바뀐다). 명단 밖 선수는 저장한 줄이 없을 때만
 *       (처음 한 번. 지난 기록은 바뀌지 않는다). 같은 수집 실행에서 다른 갱신이 이미 받은 응답이 있으면 그것을 쓴다(SharedYearByYear).</li>
 *   <li>이미 물었던 선수는 결과(실패·빈 기록 포함)와 상관없이 다시 묻지 않는다: 명단 선수는 그날, 명단 밖 선수는 답을 받았으면 다시는
 *       (12분마다 같은 요청을 되풀이하지 않게. MLB에 기록이 없는 번호를 날마다 묻지도 않게). 답을 받은 날은 mlb_ask(KOREAN_RECORDS),
 *       실패한 날은 mlb_ask(KOREAN_RECORDS_FAILED)에 적어 서버를 다시 띄워도 이어진다.</li>
 *   <li>403/429면 그대로 던져 그 실행을 멈춘다. 그 밖의 실패는 그 선수만 건너뛰고 다음 날 다시 묻는다.</li>
 * </ul>
 */
@Component
public class KoreanRecordsRefresher {

    private static final Logger log = LoggerFactory.getLogger(KoreanRecordsRefresher.class);

    private final SharedYearByYear yearByYear;
    private final PlayerRepository players;
    private final KoreanMlbSeasonRepository seasons;
    private final KoreanRecordsWriter writer;
    private final KoreanMlbProperties past;
    private final MlbAskRepository asks;
    private final Clock clock;

    public KoreanRecordsRefresher(SharedYearByYear yearByYear, PlayerRepository players,
                                  KoreanMlbSeasonRepository seasons, KoreanRecordsWriter writer, KoreanMlbProperties past,
                                  MlbAskRepository asks, Clock clock) {
        this.yearByYear = yearByYear;
        this.players = players;
        this.seasons = seasons;
        this.writer = writer;
        this.past = past;
        this.asks = asks;
        this.clock = clock;
    }

    /** 받을 선수 한 명(명단 선수면 current) */
    record Target(long mlbId, String nameKo, Role role, boolean current) {

        /** mlb_ask에 적는 열쇠: MLB 선수 번호 */
        String askKey() {
            return String.valueOf(mlbId);
        }
    }

    /**
     * 아직 받지 않은 선수의 시즌별 기록을 받는다.
     *
     * @return 수집 기록 메시지에 붙일 한 줄. 할 일이 없었으면 빈 문자열
     * @throws MlbBlockedException 403/429
     */
    public String refresh() {
        Instant now = clock.instant();
        Instant startOfDay = UtcDay.startOf(now);
        Set<Long> saved = Set.copyOf(seasons.findMlbIds());
        Set<Long> freshToday = Set.copyOf(seasons.findMlbIdsFetchedSince(startOfDay));
        Set<String> answered = Set.copyOf(asks.findKeys(MlbAsk.Subject.KOREAN_RECORDS));
        Set<String> answeredToday = Set.copyOf(asks.findKeysAskedSince(MlbAsk.Subject.KOREAN_RECORDS, startOfDay));
        Set<String> failedToday = Set.copyOf(asks.findKeysAskedSince(MlbAsk.Subject.KOREAN_RECORDS_FAILED, startOfDay));
        List<Target> due = targets().stream()
                .filter(t -> !failedToday.contains(t.askKey()))
                .filter(t -> t.current()
                        ? !answeredToday.contains(t.askKey()) && !freshToday.contains(t.mlbId())
                        : !answered.contains(t.askKey()) && !saved.contains(t.mlbId()))
                .toList();
        if (due.isEmpty()) {
            return "";
        }
        int done = 0;
        int failed = 0;
        for (Target target : due) {
            try {
                Map<Integer, KoreanMlbSeason.Counts> counts = seasonCounts(
                        yearByYear.get(target.mlbId(), MlbClient.Group.of(target.role())), target.role());
                writer.save(target.mlbId(), PlayerSeasonMetric.Group.of(target.role()), counts, now);
                // 저장한 뒤에 적는다. 저장이 실패했는데 '답을 받음'만 남으면 명단 밖 선수를 다시는 묻지 않게 된다
                asks.markAsked(MlbAsk.Subject.KOREAN_RECORDS, target.askKey(), now);
                done++;
            } catch (MlbBlockedException e) {
                throw e;
            } catch (MlbApiException e) {
                log.warn("[mlb] {}: korean records failed, will retry tomorrow ({})", target.nameKo(), e.getMessage());
                asks.markAsked(MlbAsk.Subject.KOREAN_RECORDS_FAILED, target.askKey(), now);
                failed++;
            }
        }
        return "한국인 역대 기록 " + done + "명" + (failed > 0 ? ", 실패 " + failed + "명" : "");
    }

    /** 명단 선수(MLB 번호 있는 선수) 먼저, 그다음 명단 밖 선수. 번호가 겹치면 명단 쪽만 */
    List<Target> targets() {
        Map<Long, Target> byId = new LinkedHashMap<>();
        for (Player player : players.findByMlbIdIsNotNull()) {
            byId.put(player.getMlbId(), new Target(player.getMlbId(), player.getNameKo(), player.role(), true));
        }
        for (KoreanMlbProperties.Entry entry : past.past()) {
            if (entry.mlbId() != null) {
                byId.putIfAbsent(entry.mlbId(), new Target(entry.mlbId(), entry.nameKo(), entry.asRole(), false));
            }
        }
        return new ArrayList<>(byId.values());
    }

    /** yearByYear 줄들 → 시즌마다 개수 기록(여러 팀 시즌은 MlbSeasonSplit.pick으로 고른 줄을 더한다) */
    static Map<Integer, KoreanMlbSeason.Counts> seasonCounts(List<MlbSeasonSplit> splits, Role role) {
        Map<Integer, KoreanMlbSeason.Counts> result = new TreeMap<>();
        MlbSeasonSplit.bySeason(splits).forEach((year, lines) -> {
            List<MlbSeasonSplit> use = MlbSeasonSplit.pick(lines);
            result.put(year, role == Role.PITCHER
                    ? new KoreanMlbSeason.Counts(sum(use, MlbSeasonSplit.Stat::gamesPlayed), null, null, null, null,
                            sum(use, MlbSeasonSplit.Stat::wins), sum(use, MlbSeasonSplit.Stat::saves),
                            sum(use, MlbSeasonSplit.Stat::strikeOuts))
                    : new KoreanMlbSeason.Counts(sum(use, MlbSeasonSplit.Stat::gamesPlayed),
                            sum(use, MlbSeasonSplit.Stat::hits), sum(use, MlbSeasonSplit.Stat::homeRuns),
                            sum(use, MlbSeasonSplit.Stat::rbi), sum(use, MlbSeasonSplit.Stat::stolenBases), null, null,
                            null));
        });
        return result;
    }
}
