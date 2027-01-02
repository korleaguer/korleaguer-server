package com.korleaguer;

import com.korleaguer.api.game.GameDetailService;
import com.korleaguer.api.web.BaseballController;
import com.korleaguer.ingest.AdminController;
import com.korleaguer.ingest.GameDetailIngest;
import com.korleaguer.ingest.GameIngest;
import com.korleaguer.ingest.GameRecapIngest;
import com.korleaguer.ingest.HighlightTitleIngest;
import com.korleaguer.ingest.IngestRunner;
import com.korleaguer.ingest.IngestScheduler;
import com.korleaguer.ingest.IngestService;
import com.korleaguer.ingest.NewsCollector;
import com.korleaguer.ingest.NewsScheduler;
import com.korleaguer.ingest.PastSeasonRefresher;
import com.korleaguer.ingest.PhotoScheduler;
import com.korleaguer.ingest.PhotoStore;
import com.korleaguer.ingest.StartupIngest;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.transaction.annotation.AnnotationTransactionAttributeSource;
import org.springframework.transaction.interceptor.TransactionAttributeSource;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 키 중복 오류(DataIntegrityViolationException)를 잡아 넘기는 여섯 곳은 바깥 트랜잭션이 없어야 맞다.
 * <p>
 * 바깥 트랜잭션이 없으면 저장소의 save가 제 트랜잭션에서 끝나므로, 키 중복은 save에서 바로 예외로 나오고 잡으면 끝난다.
 * 바깥 트랜잭션이 있으면 두 가지로 깨진다. 즉시 INSERT하는 엔티티(자동 번호 키)는 실패가 바깥 트랜잭션을 rollback-only로
 * 표시해, 예외를 잡아도 바깥이 끝날 때 UnexpectedRollbackException이 난다. 키를 직접 주는 엔티티(merge)는 INSERT가 바깥
 * 커밋 때로 미뤄져, 예외가 catch 밖에서 난다.
 * <p>
 * 그래서 잡는 메서드와, 거기까지 부르는 경로(컨트롤러·스케줄·수집 단계)에 트랜잭션이 걸리지 않는지 스프링이 트랜잭션을 거는
 * 기준(@Transactional 해석)으로 본다. 어느 하나에 @Transactional을 붙이면 이 테스트가 실패한다. 트랜잭션이 꼭 필요해지면
 * 그 저장만 새 트랜잭션(REQUIRES_NEW, OptionalReads 참고)으로 떼어 낸다.
 */
class DuplicateKeyOutsideTransactionTest {

    private static final TransactionAttributeSource TRANSACTIONS = new AnnotationTransactionAttributeSource();

    static Stream<Arguments> pathsToDuplicateKeyCatches() {
        return Stream.of(
                // 공 영상 주소: 같은 공을 두 요청이 동시에 처음 물을 때
                Arguments.of(GameDetailService.class, "clip"),
                Arguments.of(BaseballController.class, "clip"),
                // 하이라이트 제목 번역: 배포 중 겹쳐 뜬 옛 서버가 같은 제목을 먼저 저장할 때
                Arguments.of(HighlightTitleIngest.class, "translate"),
                // 경기 상세의 '받아 봤음': 배포 중 겹쳐 뜬 옛 서버가 같은 선수·경기의 상세를 먼저 넣을 때
                Arguments.of(GameDetailIngest.class, "fill"),
                // 경기 하이라이트: 배포 중 겹쳐 뜬 옛 서버가 같은 경기를 먼저 넣을 때(새 경기는 상세를 받는 refresh·fill이 함께 저장한다)
                Arguments.of(GameRecapIngest.class, "fill"),
                Arguments.of(GameRecapIngest.class, "keep"),
                Arguments.of(GameDetailIngest.class, "refresh"),
                Arguments.of(GameIngest.class, "refreshGames"),
                Arguments.of(GameIngest.class, "refreshRecent"),
                Arguments.of(GameIngest.class, "recheckFinals"),
                Arguments.of(GameIngest.class, "retryPastPostseason"),
                Arguments.of(GameIngest.class, "backfillSeason"),
                Arguments.of(IngestService.class, "ingestGames"),
                Arguments.of(IngestService.class, "ingestSeason"),
                Arguments.of(PastSeasonRefresher.class, "refresh"),
                Arguments.of(AdminController.class, "ingestGames"),
                Arguments.of(AdminController.class, "ingestSeason"),
                Arguments.of(IngestService.class, "catchUp"),
                Arguments.of(IngestRunner.class, "run"),
                Arguments.of(IngestScheduler.class, "tick"),
                Arguments.of(StartupIngest.class, "run"),
                Arguments.of(AdminController.class, "catchUp"),
                // 기사 수집: 같은 기사를 동시에 저장할 때
                Arguments.of(NewsCollector.class, "collect"),
                Arguments.of(NewsScheduler.class, "tick"),
                // 사진 저장: 같은 사진을 동시에 처음 저장할 때
                Arguments.of(PhotoStore.class, "refresh"),
                Arguments.of(PhotoScheduler.class, "tick"),
                Arguments.of(PhotoScheduler.class, "warmUp"));
    }

    @ParameterizedTest(name = "{0}.{1}")
    @MethodSource("pathsToDuplicateKeyCatches")
    @DisplayName("같은 행을 동시에 저장할 때 키 중복 오류를 잡고 넘어가는 곳과 거기까지 부르는 경로에는 트랜잭션이 걸리지 않는다")
    void runsWithoutAnOuterTransaction(Class<?> type, String name) {
        // when
        List<Method> methods = Arrays.stream(type.getDeclaredMethods())
                .filter(m -> m.getName().equals(name) && Modifier.isPublic(m.getModifiers()) && !m.isSynthetic())
                .toList();

        // then
        assertThat(methods).as("%s.%s (renamed? update this list)", type.getSimpleName(), name).isNotEmpty();
        for (Method method : methods) {
            assertThat(TRANSACTIONS.getTransactionAttribute(method, type))
                    .as("%s must run without an outer transaction", method)
                    .isNull();
        }
    }
}
