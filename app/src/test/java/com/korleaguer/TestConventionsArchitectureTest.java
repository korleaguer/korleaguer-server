package com.korleaguer;

import com.tngtech.archunit.core.domain.JavaMethod;
import com.tngtech.archunit.core.importer.Location;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.junit.LocationProvider;
import com.tngtech.archunit.lang.ArchCondition;
import com.tngtech.archunit.lang.ArchRule;
import com.tngtech.archunit.lang.ConditionEvents;
import com.tngtech.archunit.lang.SimpleConditionEvent;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestClassOrder;
import org.junit.jupiter.api.TestFactory;
import org.junit.jupiter.api.TestMethodOrder;
import org.junit.jupiter.api.TestTemplate;
import org.junit.jupiter.params.ParameterizedTest;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.methods;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noMethods;

/**
 * 모든 모듈 테스트 코드에 걸리는 규칙(TESTING.md). 리뷰에서 되풀이된 지적을 테스트가 먼저 잡는다.
 * <p>
 * 모듈마다 테스트 클래스는 그 모듈의 빌드 폴더에만 있어서, 모든 모듈을 아는 app 모듈에서 각 모듈의
 * {@code build/classes/java/test}를 읽는다(app/build.gradle이 그 폴더들을 먼저 컴파일한다).
 */
@AnalyzeClasses(locations = TestConventionsArchitectureTest.AllModuleTests.class)
class TestConventionsArchitectureTest {

    /** settings.gradle의 모듈. 모듈을 더하면 여기에도 더한다(빠진 모듈 폴더가 없으면 테스트가 실패해 알려 준다) */
    private static final List<String> MODULES = List.of("core", "client", "batch", "api", "member", "app");

    /** 테스트는 혼자 돌려도 통과해야 한다. 앞 테스트가 남긴 줄이나 옮겨 둔 시계에 기대지 않고 그 테스트의 given에서 준비한다 */
    @ArchTest
    static final ArchRule noFixedClassOrder = noClasses()
            .should().beAnnotatedWith(TestMethodOrder.class)
            .orShould().beAnnotatedWith(TestClassOrder.class)
            .orShould().beAnnotatedWith(Order.class)
            .as("테스트 클래스는 @TestMethodOrder·@TestClassOrder·@Order로 순서를 정하지 않는다(테스트는 혼자 돌려도 통과해야 한다, TESTING.md)");

    @ArchTest
    static final ArchRule noFixedMethodOrder = noMethods()
            .should().beAnnotatedWith(Order.class)
            .as("테스트 메서드는 @Order로 순서를 정하지 않는다(테스트는 혼자 돌려도 통과해야 한다, TESTING.md)");

    /** 메서드 이름은 영어라, 무엇을 보는 테스트인지는 @DisplayName의 한국어 문장으로 읽는다 */
    @ArchTest
    static final ArchRule testsHaveDisplayName = methods()
            .that().areAnnotatedWith(Test.class).or().areAnnotatedWith(ParameterizedTest.class)
            .or().areAnnotatedWith(RepeatedTest.class).or().areAnnotatedWith(TestFactory.class)
            .or().areAnnotatedWith(TestTemplate.class)
            .should().beAnnotatedWith(DisplayName.class)
            .as("@Test·@ParameterizedTest 같은 테스트 메서드에는 무엇을 보는지 @DisplayName을 단다(TESTING.md)");

    /** 값만 다른 경우를 묶었으면 보고서의 줄마다 어느 값이었는지 보이게 name에 적는다 */
    @ArchTest
    static final ArchRule parameterizedTestsShowValues = methods()
            .that().areAnnotatedWith(ParameterizedTest.class)
            .should(new ArchCondition<>("set name") {
                @Override
                public void check(JavaMethod method, ConditionEvents events) {
                    String name = method.getAnnotationOfType(ParameterizedTest.class).name();
                    if (name.equals(defaultName())) {
                        events.add(SimpleConditionEvent.violated(method, method.getFullName() + " 에 name이 없다"));
                    }
                }
            })
            .as("@ParameterizedTest에는 줄마다 값을 보이는 name을 적는다(TESTING.md)");

    private static String defaultName() {
        try {
            return (String) ParameterizedTest.class.getMethod("name").getDefaultValue();
        } catch (NoSuchMethodException e) {
            throw new IllegalStateException(e);
        }
    }

    /** 모든 모듈의 컴파일된 테스트 클래스 폴더. 테스트는 app 폴더에서 돈다(Gradle 기본) */
    static final class AllModuleTests implements LocationProvider {
        @Override
        public Set<Location> get(Class<?> testClass) {
            return MODULES.stream()
                    .map(module -> Path.of("..", module, "build", "classes", "java", "test").toAbsolutePath().normalize())
                    .peek(dir -> {
                        if (!Files.isDirectory(dir)) {
                            throw new IllegalStateException(dir + " 가 없다. ./gradlew :app:test로 돌리면 모든 모듈 테스트를 먼저 컴파일한다");
                        }
                    })
                    .map(Location::of)
                    .collect(Collectors.toSet());
        }
    }
}
