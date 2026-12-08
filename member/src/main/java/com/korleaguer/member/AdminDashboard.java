package com.korleaguer.member;

import io.swagger.v3.oas.annotations.media.Schema;
import org.jspecify.annotations.Nullable;

import java.time.Instant;
import java.util.List;

/**
 * 관리자 대시보드(이슈 #526). 서비스 상태를 한눈에 보는 숫자만 둔다. 모두 DB와 빌드 정보에서 읽은 사실이고,
 * 읽지 못한 값은 null이다(웹은 '없음'으로 보인다).
 *
 * @param members            회원
 * @param ingest             MLB 기록 수집
 * @param news               기사 수집과 AI 요약
 * @param photos             선수 사진
 * @param commit             지금 도는 서버의 커밋(빌드 정보, 로컬은 local). 빌드 정보가 없으면 null
 * @param recentAdminActions 최근 관리자 작업 다섯 개(늦은 순)
 * @param generatedAt        이 숫자를 센 시각
 */
public record AdminDashboard(Members members, Ingest ingest, News news, Photos photos, @Nullable String commit,
                             List<AdminAction> recentAdminActions, Instant generatedAt) {

    /**
     * @param total            계정 수
     * @param joinedLast7Days  최근 7일(지금부터 168시간) 안에 만든 계정 수
     * @param loggedInSessions 끝나지 않은 로그인 세션 수(한 사람이 기기마다 하나씩 가질 수 있다)
     * @param kakao            카카오 계정 수
     * @param google           구글 계정 수
     */
    public record Members(long total, long joinedLast7Days, long loggedInSessions, long kakao, long google) {
    }

    /**
     * @param latest         가장 최근에 시작한 수집. 한 번도 없으면 null
     * @param lastSuccessAt  성공으로 끝난 가장 최근 수집이 끝난 시각. 없으면 null
     * @param recentFailures 최근 7일 안에 실패(FAILED)하거나 MLB가 막아 멈춘(BLOCKED) 수집 다섯 개(늦은 순)
     */
    public record Ingest(@Nullable IngestRun latest, @Nullable Instant lastSuccessAt, List<IngestRun> recentFailures) {
    }

    /**
     * 수집 한 번. kind·status는 domain.IngestKind·IngestStatus 이름이다
     *
     * @param message 수집이 남긴 한 줄(실패 이유 등). 없으면 null
     */
    public record IngestRun(@Schema(allowableValues = {"PLAYERS", "SEASON", "GAMES", "SCHEDULED", "PLAYER_SEASON"}) String kind,
                            @Schema(allowableValues = {"RUNNING", "SUCCESS", "BLOCKED", "FAILED"}) String status,
                            Instant startedAt, @Nullable Instant finishedAt, @Nullable String message) {
    }

    /**
     * @param fetchedLast24h       최근 24시간 안에 받은 기사 수(화면에 보이는지와 관계없이)
     * @param summaryFailedLast24h 그 가운데 AI 요약을 한 번 이상 실패하고 아직 요약이 없는 기사 수
     */
    public record News(long fetchedLast24h, long summaryFailedLast24h) {
    }

    /**
     * @param expected 원본에서 받아야 하는 사진 수(우리 파일로 두는 편집본은 빼고). 공식 사진을 끄거나 샘플 데이터면 0
     * @param missing  그 가운데 아직 한 번도 받지 못한 사진 수(화면에는 이름 첫 글자 원이 나간다)
     */
    public record Photos(int expected, int missing) {
    }

    /**
     * 관리자 작업 한 번(admin_audit 한 줄)
     *
     * @param detail 컨트롤러가 붙인 설명. 없으면 null
     */
    public record AdminAction(long accountId, Instant at, String method, String path, int status,
                              @Nullable String detail) {
    }
}
