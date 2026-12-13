package com.korleaguer;

import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchRule;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.Year;
import java.time.YearMonth;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.TimeZone;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

/**
 * 모든 모듈 운영 코드의 시계 규칙. 지금 시각은 스프링 빈 Clock(AppConfig, UTC)에서 읽는다. 그래야 테스트가 시계를 옮겨
 * 시즌 중·비시즌을 시험하고, 서버 시간대와 상관없이 같은 날짜가 나온다(리뷰에서 되풀이된 지적).
 */
@AnalyzeClasses(packages = "com.korleaguer", importOptions = ImportOption.DoNotIncludeTests.class)
class ClockArchitectureTest {

    /** 인자 없는 now()는 서버 시계와 시간대를 바로 읽는다. now(clock)를 쓴다 */
    @ArchTest
    static final ArchRule noSystemClockNow = noClasses()
            .should().callMethod(Instant.class, "now")
            .orShould().callMethod(LocalDate.class, "now")
            .orShould().callMethod(LocalDateTime.class, "now")
            .orShould().callMethod(LocalTime.class, "now")
            .orShould().callMethod(ZonedDateTime.class, "now")
            .orShould().callMethod(OffsetDateTime.class, "now")
            .orShould().callMethod(YearMonth.class, "now")
            .orShould().callMethod(Year.class, "now")
            .orShould().callMethod(Clock.class, "systemDefaultZone")
            .as("운영 코드는 인자 없는 now()로 서버 시계를 바로 읽지 않고 스프링 빈 Clock을 받아 now(clock)를 쓴다");

    /**
     * 서버 시간대는 배포한 곳마다 다르다. 날짜를 가를 때는 정한 시간대(ZoneOffset.UTC, 경기 날짜는 그 리그 시간대)를 쓴다.
     * AdminIngestController만 예외다: Spring Session의 정리 작업이 zone 없이 JVM 기본 시간대로 돌아서, 관리 화면에 보일
     * 다음 실행 시각도 같은 시간대로 세야 맞는다
     */
    @ArchTest
    static final ArchRule noSystemTimeZone = noClasses()
            .that().doNotHaveFullyQualifiedName("com.korleaguer.ingest.AdminIngestController")
            .should().callMethod(ZoneId.class, "systemDefault")
            .orShould().callMethod(TimeZone.class, "getDefault")
            .as("운영 코드는 서버 기본 시간대(ZoneId.systemDefault)로 날짜를 가르지 않고 정한 시간대를 쓴다");
}
