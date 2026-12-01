package com.korleaguer.config;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.validation.autoconfigure.ValidationAutoConfiguration;
import org.springframework.context.annotation.Configuration;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** 꼭 있어야 하는 설정이 비면 앱이 시작 단계에서 멈춘다(배포 스크립트는 그러면 옛 자리를 그대로 둔다) */
class SettingsValidationTest {

    /** 운영 설정 파일과 같은 모양의 값(값 자체는 지어낸 것) */
    private static final List<String> VALID = List.of(
            "korleaguer.data-source=mlb",
            "korleaguer.ingest.cron=0 */12 * * * *",
            "korleaguer.images.player-photo-template=https://photo.example/{mlbId}",
            "korleaguer.images.kbo-photo-template=https://photo.example/{season}/{kboId}",
            "korleaguer.mlb.base-url=https://mlb.example",
            "korleaguer.mlb.user-agent=korleaguer/test",
            "korleaguer.news.cron=0 */30 * * * *",
            "korleaguer.news.user-agent=korleaguer/test",
            "korleaguer.news.sources[0].publisher=마이데일리",
            "korleaguer.news.sources[0].feed-url=https://news.example/rss.xml",
            "korleaguer.news.summary-model=claude-test");

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(ValidationAutoConfiguration.class))
            .withUserConfiguration(Settings.class);

    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties({KorleaguerProperties.class, NewsProperties.class})
    static class Settings {
    }

    @Test
    @DisplayName("꼭 있어야 하는 설정이 모두 있으면 앱이 뜬다. 시즌과 관리 토큰은 비어 있어도 된다")
    void startsWithEveryRequiredSetting() {
        // given
        List<String> values = new ArrayList<>(VALID);
        values.add("korleaguer.season=");
        values.add("korleaguer.admin.token=");

        // when // then
        runner.withPropertyValues(values.toArray(String[]::new))
                .run(context -> assertThat(context).hasNotFailed());
    }

    @ParameterizedTest(name = "{0}이 비면 앱이 뜨지 않는다")
    @ValueSource(strings = {
            "korleaguer.data-source", "korleaguer.ingest.cron", "korleaguer.images.player-photo-template",
            "korleaguer.images.kbo-photo-template", "korleaguer.mlb.base-url", "korleaguer.mlb.user-agent",
            "korleaguer.news.cron", "korleaguer.news.user-agent", "korleaguer.news.sources[0].publisher",
            "korleaguer.news.sources[0].feed-url", "korleaguer.news.summary-model"})
    @DisplayName("꼭 있어야 하는 설정이 비면 앱이 시작 단계에서 멈춘다")
    void blankRequiredSettingStopsTheApp(String key) {
        // given
        List<String> values = new ArrayList<>(VALID);
        values.add(key + "= ");

        // when // then
        runner.withPropertyValues(values.toArray(String[]::new))
                .run(context -> assertThat(context).hasFailed());
    }
}
