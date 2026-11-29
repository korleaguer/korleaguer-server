package com.korleaguer.ingest;

import com.korleaguer.client.MlbClient;
import com.korleaguer.client.MlbSeasonSplit;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 선수의 MLB 시즌별 기록(yearByYear)을 하루(UTC 날짜)에 선수·묶음(타격·투구)마다 한 번만 받는다(이슈 #345).
 * <ul>
 *   <li>MLB 안 위치(LeaguePositionRefresher), 한국인 역대 기록(KoreanRecordsRefresher), 비시즌 시즌 지표(SeasonMetricRefresher)가
 *       모두 선수마다 하루 한 번 같은 응답을 쓴다. 따로 받으면 같은 날 같은 요청을 두세 번 한다.</li>
 *   <li>받은 응답만 담아 둔다. 실패는 담지 않아서 다음에 부르면 다시 묻는다(실패 뒤 언제 다시 물을지는 부르는 쪽이 정한다).</li>
 *   <li>날짜가 바뀌면 전날 받은 것을 모두 버린다. 서버를 다시 띄우면 비고, 그날 처음 부르는 곳이 한 번 더 받는다.</li>
 * </ul>
 */
@Component
class DailyYearByYear {

    private final MlbClient client;
    private final Clock clock;
    private final Map<Key, List<MlbSeasonSplit>> received = new HashMap<>();
    private LocalDate day;

    DailyYearByYear(MlbClient client, Clock clock) {
        this.client = client;
        this.clock = clock;
    }

    /** 오늘 이미 받았으면 그 응답, 아니면 MLB에 묻는다. MLB 오류는 그대로 던진다 */
    synchronized List<MlbSeasonSplit> get(long mlbId, MlbClient.Group group) {
        LocalDate today = UtcDay.of(clock.instant());
        if (!today.equals(day)) {
            received.clear();
            day = today;
        }
        Key key = new Key(mlbId, group);
        List<MlbSeasonSplit> splits = received.get(key);
        if (splits == null) {
            splits = client.getYearByYear(mlbId, group);
            received.put(key, splits);
        }
        return splits;
    }

    private record Key(long mlbId, MlbClient.Group group) {
    }
}
