package com.korleaguer.ingest;

import com.korleaguer.client.MlbClient;
import com.korleaguer.client.MlbSeasonSplit;
import org.springframework.stereotype.Component;

import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 수집 한 번(IngestService.run) 동안 선수의 MLB 시즌별 기록(yearByYear)을 선수·묶음(타격·투구)마다 한 번만 받는다(이슈 #345).
 * <ul>
 *   <li>비시즌 시즌 지표(SeasonMetricRefresher), MLB 안 위치(LeaguePositionRefresher), 한국인 역대 기록(KoreanRecordsRefresher)은
 *       같은 실행 안에서 차례로 돌며 선수마다 같은 응답을 쓴다. 따로 받으면 하루 첫 실행에서 같은 요청을 두세 번 한다.</li>
 *   <li>실행이 끝나면 비운다(IngestService.run). 실패한 갱신이 다음 실행에서 다시 물을 때는 전처럼 새로 받는다
 *       (시즌 중에는 몇 시간 뒤의 기록이 다르다).</li>
 *   <li>받은 응답만 담는다. 실패는 담지 않아서 같은 실행에서 다음에 부르는 곳은 다시 묻는다.</li>
 * </ul>
 */
@Component
class SharedYearByYear {

    private final MlbClient client;
    private final Map<Key, List<MlbSeasonSplit>> received = new HashMap<>();

    SharedYearByYear(MlbClient client) {
        this.client = client;
    }

    /** 이번 실행에서 이미 받았으면 그 응답, 아니면 MLB에 묻는다. MLB 오류는 그대로 던진다 */
    synchronized List<MlbSeasonSplit> get(long mlbId, MlbClient.Group group) {
        Key key = new Key(mlbId, group);
        List<MlbSeasonSplit> splits = received.get(key);
        if (splits == null) {
            splits = Collections.unmodifiableList(client.getYearByYear(mlbId, group));
            received.put(key, splits);
        }
        return splits;
    }

    /** 실행이 끝나면 담아 둔 응답을 버린다 */
    synchronized void clear() {
        received.clear();
    }

    private record Key(long mlbId, MlbClient.Group group) {
    }
}
