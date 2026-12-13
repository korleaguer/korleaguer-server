package com.korleaguer.api;

import com.korleaguer.domain.Batting;
import com.korleaguer.domain.Pitching;
import com.tngtech.archunit.base.DescribedPredicate;
import com.tngtech.archunit.core.domain.JavaConstructorCall;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchRule;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static com.tngtech.archunit.library.freeze.FreezingArchRule.freeze;

/**
 * api 모듈 테스트 코드 규칙(TESTING.md '준비 데이터'). 운영 코드 규칙은 {@link ApiArchitectureTest}가, 모든 모듈에 걸리는
 * 테스트 규칙(표시 이름·순서)은 app 모듈의 {@code TestConventionsArchitectureTest}가 본다.
 * <p>
 * 규칙을 넣을 때(2026-12-13) 이미 어기던 곳은 얼려 두었다(archunit.properties). 얼린 곳은 이어서 고쳐 0곳으로 만든다
 * (ARCHITECTURE.md §4·§5).
 */
@AnalyzeClasses(packages = "com.korleaguer.api", importOptions = ImportOption.OnlyIncludeTests.class)
class ApiTestCodeArchitectureTest {

    private static final DescribedPredicate<JavaConstructorCall> RECORD_CONSTRUCTOR = new DescribedPredicate<>(
            "Batting·Pitching 생성자") {
        @Override
        public boolean test(JavaConstructorCall call) {
            return call.getTargetOwner().isEquivalentTo(Batting.class)
                    || call.getTargetOwner().isEquivalentTo(Pitching.class);
        }
    };

    /**
     * 타격·투구 기록은 숫자 열몇 개를 늘어놓아 만들지 않고 BattingLine·PitchingLine으로 쓰는 칸 이름만 적는다.
     * 숫자만 늘어놓으면 어느 칸이 안타이고 어느 칸이 볼넷인지 읽는 사람이 생성자를 열어 세어야 한다(리뷰에서 되풀이된 지적)
     */
    @ArchTest
    static final ArchRule recordsAreBuiltWithLineHelpers = freeze(noClasses()
            .that().doNotHaveFullyQualifiedName("com.korleaguer.api.season.BattingLine")
            .and().doNotHaveFullyQualifiedName("com.korleaguer.api.season.PitchingLine")
            .should().callConstructorWhere(RECORD_CONSTRUCTOR)
            .as("api 테스트는 타격·투구 기록을 BattingLine·PitchingLine으로 만든다(Batting·Pitching 생성자를 직접 부르지 않는다)"));
}
