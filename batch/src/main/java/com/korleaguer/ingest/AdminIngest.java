package com.korleaguer.ingest;

import io.swagger.v3.oas.annotations.media.Schema;
import org.jspecify.annotations.Nullable;

import java.time.Instant;
import java.util.List;

/**
 * 관리자 수집·데이터 운영 화면(/api/admin/ingest/**, 이슈 #529)의 응답. 모두 DB·설정·이 서버 메모리에서 읽은 사실이고,
 * 모르는 값은 null이다(웹은 '없음'으로 보인다).
 */
public final class AdminIngest {

    private AdminIngest() {
    }

    /**
     * 수집 기록(늦게 시작한 순)
     *
     * @param running 지금 어느 수집이 돌고 있는지(수집 잠금). 실행 버튼을 누르면 409가 나는 때다
     * @param runs    최근 수집 기록 50개
     */
    public record Runs(boolean running, List<Run> runs) {
    }

    /**
     * 수집 한 번(ingest_log 한 줄). kind·status는 domain.IngestKind·IngestStatus 이름이다
     *
     * @param message      수집이 남긴 한 줄(받은 것, 실패 이유). 도는 중이면 null
     * @param requestsUsed 이 수집이 쓴 MLB 요청 수. 도는 중이면 null
     * @param finishedAt   끝난 시각. 도는 중이거나 서버가 도중에 내려가 끝을 적지 못했으면 null
     */
    public record Run(long id,
                      @Schema(allowableValues = {"PLAYERS", "SEASON", "GAMES", "SCHEDULED", "PLAYER_SEASON"}) String kind,
                      @Schema(allowableValues = {"RUNNING", "SUCCESS", "BLOCKED", "FAILED"}) String status,
                      Instant startedAt, @Nullable Instant finishedAt, @Nullable String message,
                      @Nullable Integer requestsUsed) {
    }

    /**
     * 수집을 뒤에서 돌리기 시작했다. 결과는 수집 기록(Runs)에 RUNNING 줄로 나타났다가 끝나면 바뀐다
     *
     * @param kind 시작한 수집 종류
     */
    public record Started(@Schema(allowableValues = {"PLAYERS", "SEASON", "GAMES", "SCHEDULED"}) String kind) {
    }

    /** 원본에서 받는 선수 사진 목록(받을 것이 급한 순: 없음 → 주소 바뀜 → 오래 전에 받은 것) */
    public record Photos(List<Photo> photos) {
    }

    /**
     * 사진 한 장
     *
     * @param key        사진 이름(mlb-808982, kbo-67341-2023). 다시 받기 주소에 쓴다
     * @param playerName 명단·포스팅에서 찾은 선수 이름. 찾지 못하면 null
     * @param state      STORED 받아 둠 / MISSING 아직 못 받음(화면은 이름 첫 글자 원) / SOURCE_CHANGED 원본 주소가 바뀌었는데
     *                   새 주소에서 아직 못 받음(옛 사진을 준다)
     * @param fetchedAt  지금 저장본을 받은 시각. 없으면 null
     * @param checkedAt  원본에 마지막으로 물어본 시각(7일마다 바뀌었는지 묻는다). 없으면 null
     */
    public record Photo(String key, @Nullable String playerName,
                        @Schema(allowableValues = {"STORED", "MISSING", "SOURCE_CHANGED"}) String state,
                        @Nullable Instant fetchedAt, @Nullable Instant checkedAt) {
    }

    /**
     * 사진 한 장 다시 받기 결과
     *
     * @param result SAVED 새 그림으로 바꿈 / UNCHANGED 같은 그림이라 그대로 / PLACEHOLDER 사람 사진이 아닌 그림이라 저장 안 함 /
     *               FAILED 원본에서 받지 못함(저장본은 그대로)
     */
    public record PhotoRefetch(String key,
                               @Schema(allowableValues = {"SAVED", "UNCHANGED", "PLACEHOLDER", "FAILED"}) String result) {
    }

    /**
     * 화면 응답 캐시를 비웠다(다시 채우기는 뒤에서 한다)
     *
     * @param caches 비운 캐시 이름
     */
    public record CachesCleared(List<String> caches) {
    }

    /** 수집기가 MLB에 '오늘 이미 물었다'고 적어 둔 표시(늦게 물은 순) */
    public record MlbAsks(List<MlbAsk> asks) {
    }

    /**
     * 표시 한 줄(mlb_ask). 지우면 다음 따라잡기가 그날 한 번 더 묻는다
     *
     * @param subject domain.MlbAsk.Subject 이름. 종류를 더하면 아래 값 목록에도 더한다(빠뜨리면 AdminIngestApiTest가 실패한다)
     * @param askKey  열쇠(시즌 연도, MLB 선수 번호, '시즌 단계', 경기 번호). 열쇠가 없는 것은 null
     */
    public record MlbAsk(long id,
                         @Schema(allowableValues = {"SEASON_DATES", "LOOK_AHEAD", "KOREAN_RECORDS", "KOREAN_RECORDS_FAILED",
                                 "LEAGUE_AVERAGE_EMPTY", "LEAGUE_AVERAGE_FAILED", "STANDINGS", "TEAM_HITTERS",
                                 "OPENING_GAMES", "PAST_SEASON_FAILED", "PAST_POSTSEASON_RETRY",
                                 "GAME_TRACK_FAILED", "GAME_RECAP_FAILED"}) String subject,
                         @Nullable String askKey, @Nullable Instant askedAt) {
    }

    /**
     * 이 서버 정보
     *
     * @param commit        지금 도는 서버의 커밋(빌드 정보, 로컬은 local). 빌드 정보가 없으면 null
     * @param startedAt     이 서버(JVM)가 뜬 시각
     * @param dataMode      기록을 어디서 받나: mlb(MLB 공식 API) / sample(지어낸 샘플)
     * @param ingestRunning 지금 어느 수집이 돌고 있는지
     * @param schedules     주기 작업 넷
     * @param now           서버 시각
     */
    public record Server(@Nullable String commit, Instant startedAt,
                         @Schema(allowableValues = {"mlb", "sample"}) String dataMode, boolean ingestRunning,
                         List<Schedule> schedules, Instant now) {
    }

    /**
     * 주기 작업 하나
     *
     * @param name      INGEST 기록 수집(따라잡기) / NEWS 기사 수집 / PHOTOS 사진 챙기기 / SESSIONS 끝난 로그인 세션 지우기
     * @param enabled   이 서버에서 켜져 있는지
     * @param cron      도는 때(UTC, 초 분 시 일 월 요일)
     * @param nextRunAt 다음에 깨어날 시각. 꺼져 있으면 null
     */
    public record Schedule(@Schema(allowableValues = {"INGEST", "NEWS", "PHOTOS", "SESSIONS"}) String name,
                           boolean enabled, String cron, @Nullable Instant nextRunAt) {
    }
}
