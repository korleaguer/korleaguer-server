package com.korleaguer.config;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;


/**
 * application.properties 의 korleaguer.* 설정
 * <p>
 * season: 시즌을 이 값으로 고정한다(테스트·수동 고정용). 비워 두면(null) MLB 정규시즌 개막일로 그때그때 정한다(CurrentSeason).
 * <p>
 * 꼭 있어야 하는 값(@NotBlank)이 비면 앱이 시작 단계에서 멈춘다. 배포 스크립트는 새 자리가 healthy가 안 되면 옛 자리를 그대로 둔다.
 * 비워 두는 것이 정상인 값(season, 관리 토큰)에는 달지 않는다.
 */
@Validated
@ConfigurationProperties("korleaguer")
public record KorleaguerProperties(Integer season, @NotBlank String dataSource, @Valid Ingest ingest, Admin admin,
                                   @Valid Images images, @Valid Mlb mlb) {

    /**
     * scheduleEnabled: 자동 수집(스케줄과 앱 시작 때 따라잡기)을 켤지.
     * cron: 스케줄이 깨어나는 주기(UTC). 깨어날 때마다 할 일이 있는지 보고 필요한 것만 받는다.
     */
    public record Ingest(boolean scheduleEnabled, @NotBlank String cron) {
    }

    public record Admin(String token) {

        @Override
        public String toString() {
            return "Admin[token=***]";
        }
    }

    /**
     * officialPhotos: false면 MLB 공식 사진 주소를 응답에 넣지 않는다(photoUrl이 null).
     * playerPhotoTemplate: 사진 주소 틀. {mlbId}가 MLB 선수 번호로 바뀐다.
     * kboPhotoTemplate: KBO 시절 공식 사진 주소 틀. {kboId}가 KBO 선수 번호, {season}이 사진 시즌으로 바뀐다.
     *     MLB 사진이 없는 지난 포스팅 선배 사진에 쓴다(명단 선수의 과거 소속팀 사진은 우리가 만든 편집본).
     */
    public record Images(boolean officialPhotos, @NotBlank String playerPhotoTemplate, @NotBlank String kboPhotoTemplate) {
    }

    /**
     * MLB 공식 Stats API(키 없음). data-source가 mlb일 때만 부른다(sample은 SampleMlbClient).
     * userAgent: 우리가 누군지 밝히는 값(korleaguer/0.1). 브라우저인 척하지 않는다.
     */
    public record Mlb(@NotBlank String baseUrl, @NotBlank String userAgent) {
    }
}
