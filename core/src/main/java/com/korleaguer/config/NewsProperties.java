package com.korleaguer.config;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.ConstructorBinding;
import org.springframework.validation.annotation.Validated;

import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * korleaguer.news.* 관련 기사 수집 설정(출처 목록은 resources/news/sources.yml).
 *
 * @param enabled      스케줄 수집을 켤지. 꺼도 홈은 DB에 있는 기사를 그대로 보여 준다
 * @param cron         깨어나는 주기(UTC). 포스팅 협상 기간이 아니면 깨어나도 아무 요청도 하지 않는다
 * @param userAgent    우리가 누군지 밝히는 값. 브라우저인 척하지 않는다
 * @param robotsAgents   robots.txt에서 확인할 이름(우리 수집기 이름). 하나라도 막혀 있으면 받지 않는다
 * @param aiRobotsAgents 영어 출처(preview: ai)를 받을 때 더 확인할 이름(Claude 계열). 앞부분 출처는 우리 이름만 본다.
 *                       2026-11-11 사용자 결정으로 앞부분 출처의 기사도 우리 수집기가 받은 본문을 Claude로 요약한다
 * @param sources        기사를 받을 피드(RSS·Atom·뉴스 사이트맵). robots.txt가 허용한 곳만 적는다
 * @param summaryModel   기사 요약, 행선지 구단 고르기, 하이라이트 제목 번역에 쓰는 Claude 모델.
 *                       기본값은 application.properties 한 곳에만 둔다
 */
@Validated
@ConfigurationProperties("korleaguer.news")
public record NewsProperties(boolean enabled, @NotBlank String cron, @NotBlank String userAgent,
                             List<String> robotsAgents, List<String> aiRobotsAgents,
                             List<@Valid Source> sources, @NotBlank String summaryModel) {

    @ConstructorBinding
    public NewsProperties {
        robotsAgents = robotsAgents == null ? List.of() : List.copyOf(robotsAgents);
        aiRobotsAgents = aiRobotsAgents == null ? List.of() : List.copyOf(aiRobotsAgents);
        sources = sources == null ? List.of() : List.copyOf(sources);
    }

    public NewsProperties(boolean enabled, String cron, String userAgent, List<String> robotsAgents,
                          List<Source> sources) {
        this(enabled, cron, userAgent, robotsAgents, List.of(), sources, null);
    }

    /** 지금 기사를 받는 언론사 이름. 목록에서 뺀 언론사의 예전 기사는 화면에 내지 않는다 */
    public Set<String> publishers() {
        return sources.stream().map(Source::publisher).filter(Objects::nonNull)
                .collect(Collectors.toUnmodifiableSet());
    }

    /** 영어 MLB 매체(AI 요약 출처, preview: ai) 이름. 이 출처의 기사는 MLB 맥락 검사(MlbContext)를 하지 않는다 */
    public Set<String> aiPublishers() {
        return sources.stream().filter(Source::ai).map(Source::publisher).filter(Objects::nonNull)
                .collect(Collectors.toUnmodifiableSet());
    }

    /** AI 요약 출처를 받을 때 robots.txt에서 볼 이름 전부(우리 이름 + Claude 계열) */
    public List<String> aiAgents() {
        return java.util.stream.Stream.concat(robotsAgents.stream(), aiRobotsAgents.stream()).distinct().toList();
    }

    /**
     * 피드 하나.
     *
     * @param publisher 화면에 쓰는 언론사 이름
     * @param feedUrl   RSS·Atom 주소
     * @param zone      발행 시각에 시간대 표시가 없을 때 쓸 시간대(비우면 Asia/Seoul)
     * @param subject   선수 한 명만 다루는 피드면 그 선수 한글 이름. 그 피드의 기사는 제목에 이름이 없어도 그 선수 기사다
     * @param interval  이 피드를 다시 받는 최소 간격(비우면 깨어날 때마다). 피드가 크거나 오래 쌓이는 곳은 길게 둔다
     * @param preview   화면에서 제목 아래 무엇을 보여 줄지. lead: 피드가 주는 기사 첫머리(200자 안팎),
     *                  ai: 기사 페이지를 한 번 받아 대표 사진 주소와 Claude 한국어 요약, 비우면 제목만.
     *                  언론사 이용약관이 허락하는 만큼만 적는다(news/sources.yml 머리말)
     */
    public record Source(@NotBlank String publisher, @NotBlank String feedUrl, String zone, String subject,
                         Duration interval, String preview) {

        public static final String LEAD = "lead";
        public static final String AI = "ai";

        public boolean lead() {
            return LEAD.equals(preview == null ? null : preview.trim());
        }

        public boolean ai() {
            return AI.equals(preview == null ? null : preview.trim());
        }
    }
}
