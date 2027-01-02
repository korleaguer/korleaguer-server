package com.korleaguer.domain;

import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;

import java.time.Instant;

/**
 * 수집기가 MLB에 무엇을(subject) 어떤 열쇠로(askKey) 마지막으로 언제 물었는지(이슈 #460). (무엇, 열쇠)마다 한 줄이다.
 * 받은 값이 남지 않는 요청(발표 전, 빈 값, 실패)도 같은 날 다시 묻지 않게 서버를 다시 띄워도 남는 DB에 둔다.
 */
@Entity
public class MlbAsk {

    /** 무엇을 물었나. 이 이름이 DB에 그대로 들어가므로 이름을 바꾸면 그날 한 번 더 묻는다 */
    public enum Subject {
        /** 시즌 날짜(열쇠: 시즌 연도). 받았거나 아직 발표 전이라는 답을 들은 날 */
        SEASON_DATES,
        /** 앞으로 며칠 일정(열쇠 없음). 받은 날 */
        LOOK_AHEAD,
        /** 한국인 역대 기록용 시즌별 기록(열쇠: MLB 선수 번호). 답(빈 기록 포함)을 받은 날 */
        KOREAN_RECORDS,
        /** 한국인 역대 기록용 시즌별 기록(열쇠: MLB 선수 번호). 받다 실패한 날 */
        KOREAN_RECORDS_FAILED,
        /** 리그 평균(열쇠: '시즌 단계'). 값이 비어 온 날 */
        LEAGUE_AVERAGE_EMPTY,
        /** 리그 평균(열쇠: '시즌 단계'). 받다 실패한 시각 */
        LEAGUE_AVERAGE_FAILED,
        /** MLB 순위표(열쇠: 시즌). 받은 시각(이슈 #573) */
        STANDINGS,
        /** 팀 타자 시즌 기록(열쇠: '시즌 MLB 팀 번호'). 받은 시각(이슈 #573) */
        TEAM_HITTERS,
        /** 다음 시즌 개막 일정(열쇠: 다음 시즌 연도). 받은 날(이슈 #573) */
        OPENING_GAMES,
        /** 영상 목록용 지난 시즌 기록(열쇠: '시즌 MLB 선수 번호'). 받다 실패했거나 빈 답이 온 날(이슈 #594) */
        PAST_SEASON_FAILED,
        /** 지난 포스트시즌 경기 가운데 못 받은 박스스코어(열쇠 없음). 다시 물은 날(이슈 #594) */
        PAST_POSTSEASON_RETRY,
        /** 지난 경기의 공 기록 채우기(열쇠: 경기 번호). 타석별 기록을 받다 실패했거나 받은 기록으로 공 기록을 만들지 못한 시각(이슈 #601) */
        GAME_TRACK_FAILED,
        /** 지난 경기의 하이라이트 채우기(열쇠: 경기 번호). 영상 목록을 받다 실패한 시각(이슈 #629) */
        GAME_RECAP_FAILED
    }

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Enumerated(EnumType.STRING)
    private Subject subject;
    private String askKey;
    private Instant askedAt;

    protected MlbAsk() {
    }

    public MlbAsk(Subject subject, String askKey) {
        this.subject = subject;
        this.askKey = askKey;
    }

    void askedAt(Instant at) {
        this.askedAt = at;
    }

    public Long getId() {
        return id;
    }

    public Subject getSubject() {
        return subject;
    }

    public String getAskKey() {
        return askKey;
    }

    /** 마지막으로 물은 시각 */
    public Instant getAskedAt() {
        return askedAt;
    }
}
