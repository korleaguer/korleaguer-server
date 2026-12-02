package com.korleaguer.support;

import com.korleaguer.config.ResponseCaches;
import com.korleaguer.ingest.StartupIngest;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.Instant;
import java.util.List;

/**
 * 앱을 다시 띄우지 않고 막 뜬 앱과 같은 상태로 되돌린다: 표를 모두 비우고(번호도 1부터), 시계를 되돌리고, 응답 캐시를 비운 뒤
 * 앱이 뜰 때의 수집(StartupIngest)을 다시 돈다. 수집 테스트가 {@code @BeforeEach}에서 부른다(테스트마다 앱을 새로 띄우면 느리다).
 * <p>
 * 수집기가 '오늘 이미 물었다'를 DB(mlb_ask)에 두어 표만 비우면 된다(이슈 #460). 따라잡기 수집이 쓰는 빈 가운데 메모리에 남는 것은
 * 마이너 팀 단계(PlayerRefresher, 팀마다 늘 같은 답)뿐이라 결과는 같고, 그 팀 조회 요청 수만 다시 세지 않는다.
 * 기사 수집(NewsCollector)은 따라잡기에 없고, 지금 시즌(CurrentSeason)은 샘플 모드에서 고정이라 기억할 것이 없다.
 * 전용 H2 DB를 쓰는 클래스만 쓴다(H2 문법으로 비운다). 함께 쓰는 DB에서 부르면 다른 테스트의 줄까지 지운다.
 */
public final class FreshStart {

    private FreshStart() {
    }

    public static void reset(JdbcTemplate jdbc, MutableClock clock, Instant start, ResponseCaches caches,
                             StartupIngest startup) {
        List<String> tables = jdbc.queryForList("select table_name from information_schema.tables "
                + "where table_schema = 'public' and table_type = 'BASE TABLE' "
                + "and table_name <> 'flyway_schema_history'", String.class);
        jdbc.execute("set referential_integrity false");
        try {
            tables.forEach(table -> jdbc.execute("truncate table " + table + " restart identity"));
        } finally {
            jdbc.execute("set referential_integrity true");
        }
        clock.set(start);
        caches.clearAll("시험: 막 뜬 앱으로 되돌림");
        startup.run(null);
    }
}
