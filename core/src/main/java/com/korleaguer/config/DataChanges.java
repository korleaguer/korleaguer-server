package com.korleaguer.config;

import org.hibernate.resource.jdbc.spi.StatementInspector;

import java.util.Locale;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 화면용 응답에 나오는 데이터를 DB에 쓴 횟수(INSERT·UPDATE·DELETE)를 센다. 응답 캐시를 실제로 바뀔 때만 지우려고 쓴다
 * (ResponseCaches). Hibernate가 SQL을 보내기 직전에 부른다(hibernate.session_factory.statement_inspector).
 * <ul>
 *   <li>Hibernate는 값이 바뀐 엔티티만 UPDATE를 보낸다. 같은 일정·기록을 다시 받아도 내용이 같으면 세지 않는다.</li>
 *   <li>우리 코드는 DB에 Hibernate로만 쓴다(JdbcTemplate 없음). 일괄 삭제(@Modifying JPQL)도 여기를 지난다.
 *       로그인 세션 표(SPRING_SESSION*)는 Spring Session이 JDBC로 바로 써서 여기를 지나지 않는다(응답에도 나오지 않는다).</li>
 *   <li>응답에 나오지 않는 표는 세지 않는다: 수집 기록(ingest_log), MLB에 물은 시각(mlb_ask), 사진(photo, 응답의 사진 주소는
 *       저장 여부와 무관), 로그인 계정과 그 내 선수(account·account_player, 사람마다 따로 주는 주소만 읽는다. 로그인하거나 내 선수를 저장할 때마다 홈 캐시가 지워지지 않게),
 *       앱 로그인 코드(app_login_code, 이슈 #524),
 *       Flyway 기록, 공 영상 주소(play_clip)와 타석마다 들어온 공 기록(player_game_track, 이슈 #598. 둘 다 캐시하지 않는
 *       상세 API만 읽는다. 공 기록은 진행 중 경기면 수집 때마다 다시 써서, 세면 그때마다 홈 캐시까지 지워진다).</li>
 *   <li>기사 표(기사 news_article, 행선지로 거론된 구단 news_destination)는 따로 센다(homeVersion).
 *       바뀌면 기사가 나오는 홈·선수 페이지 캐시만 비운다(ResponseCaches.NEWS).</li>
 *   <li>경기 상세(player_game_detail)와 하이라이트 제목 번역(highlight_title), 경기 하이라이트(game_recap)도 따로 센다(videosVersion, 이슈 #516).
 *       영상 메뉴 목록에만 나오고(경기 상세 API는 캐시하지 않는다), 바뀌면 그 캐시만 비운다(ResponseCaches.VIDEOS).
 *       수집이 상세를 받거나 제목을 옮길 때마다 홈 캐시까지 지워지지 않게 나눈다.</li>
 * </ul>
 * Hibernate가 직접 만들므로(빈이 아니다) 값은 정적 필드에 둔다.
 */
public class DataChanges implements StatementInspector {

    private static final AtomicLong VERSION = new AtomicLong();
    private static final AtomicLong HOME_VERSION = new AtomicLong();
    private static final AtomicLong VIDEOS_VERSION = new AtomicLong();
    private static final Pattern WRITE = Pattern.compile(
            "^\\s*(?:insert\\s+into|update|delete\\s+from|merge\\s+into)\\s+[`\"]?(\\w+)", Pattern.CASE_INSENSITIVE);
    private static final Set<String> IGNORED_TABLES = Set.of("ingest_log", "photo", "flyway_schema_history", "news_blocked_host",
            "play_clip", "player_game_track", "mlb_ask", "account", "account_player", "app_login_code");
    private static final Set<String> NEWS_TABLES = Set.of("news_article", "news_destination");
    private static final Set<String> VIDEO_TABLES = Set.of("player_game_detail", "highlight_title", "game_recap");

    /** 쓴 SQL이 어느 응답을 바꿀 수 있나. HOME은 기사 표(홈과 선수 페이지), VIDEOS는 영상 메뉴 목록이다 */
    enum Scope { NONE, HOME, VIDEOS, ALL }

    /** 홈·선수·내 선수 응답 모두에 나오는 데이터를 쓴 횟수. 두 번 읽은 값이 다르면 그 사이 바뀌었을 수 있다 */
    public static long version() {
        return VERSION.get();
    }

    /** 기사 표(홈과 선수 페이지에만 나온다)를 쓴 횟수 */
    public static long homeVersion() {
        return HOME_VERSION.get();
    }

    /** 경기 상세·하이라이트 제목·경기 하이라이트 표(영상 메뉴 목록에만 나온다)를 쓴 횟수 */
    public static long videosVersion() {
        return VIDEOS_VERSION.get();
    }

    @Override
    public String inspect(String sql) {
        switch (scopeOf(sql)) {
            case ALL -> VERSION.incrementAndGet();
            case HOME -> HOME_VERSION.incrementAndGet();
            case VIDEOS -> VIDEOS_VERSION.incrementAndGet();
            case NONE -> {
            }
        }
        return sql;
    }

    static Scope scopeOf(String sql) {
        Matcher matcher = WRITE.matcher(sql);
        if (!matcher.find()) {
            return Scope.NONE;
        }
        String table = matcher.group(1).toLowerCase(Locale.ROOT);
        if (IGNORED_TABLES.contains(table)) {
            return Scope.NONE;
        }
        if (NEWS_TABLES.contains(table)) {
            return Scope.HOME;
        }
        return VIDEO_TABLES.contains(table) ? Scope.VIDEOS : Scope.ALL;
    }
}
