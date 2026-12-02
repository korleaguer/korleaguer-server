package com.korleaguer.support;

import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 저장이 실제로 되는지 보는 테스트. 테스트를 트랜잭션으로 묶어 되돌리지 않는다: 묶으면 저장(save)을 부르지 않아도 바뀐 값이
 * 저절로 DB에 반영되어, 트랜잭션 없이 도는 운영의 저장 누락을 못 잡는다(이슈 #261).
 * <p>
 * 다른 테스트와 섞이지 않는 DB 하나를 이 애너테이션을 단 클래스끼리 함께 쓴다(스프링도 한 번만 뜬다). 이 DB에도 앱 시작 때
 * 샘플 수집이 줄을 넣는다. 되돌리지 않으므로 무엇을 지울지는 표마다 정한다(TESTING.md '커밋하는 DB에서는 쓰는 줄을 테스트
 * 앞에서 지운다').
 * <ul>
 *   <li>샘플 줄이 없는 표(기사, 거론 구단 등)는 {@code @BeforeEach}에서 통째로 비운다. 운영 코드가 표 전체를 보거나
 *       지우면(목록에 없는 사진을 모두 지우는 작업 등) 그 표도 통째로 비운다.</li>
 *   <li>샘플 줄이 있는 표(선수, 팀, 소속, 경기 등)는 비우지 않고, 이 클래스가 만든 줄만 테스트 앞뒤로 지운다.
 *       만드는 줄은 샘플과 겹치지 않는 선수 이름과 구단으로 만든다.</li>
 * </ul>
 */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@SpringBootTest(properties = "spring.datasource.url=${KORLEAGUER_COMMITTED_DB_URL:"
        + "jdbc:h2:mem:committed-test;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1}")
@ActiveProfiles("test")
public @interface CommittedDbTest {
}
