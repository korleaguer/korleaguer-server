package com.korleaguer.domain;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

public interface MlbAskRepository extends JpaRepository<MlbAsk, Long> {

    Optional<MlbAsk> findBySubjectAndAskKey(MlbAsk.Subject subject, String askKey);

    /** 한 번이라도 물은 열쇠들 */
    @Query("select a.askKey from MlbAsk a where a.subject = :subject")
    List<String> findKeys(MlbAsk.Subject subject);

    /** since 이후(그 시각 포함)에 물은 열쇠들 */
    @Query("select a.askKey from MlbAsk a where a.subject = :subject and a.askedAt >= :since")
    List<String> findKeysAskedSince(MlbAsk.Subject subject, Instant since);

    /** 마지막으로 물은 시각. 물은 적이 없으면 빈 값 */
    default Optional<Instant> lastAsked(MlbAsk.Subject subject, String askKey) {
        return findBySubjectAndAskKey(subject, askKey).map(MlbAsk::getAskedAt);
    }

    /** since 이후(그 시각 포함)에 물었는지 */
    default boolean askedSince(MlbAsk.Subject subject, String askKey, Instant since) {
        return lastAsked(subject, askKey).map(at -> !at.isBefore(since)).orElse(false);
    }

    /** 물은 시각을 적는다(그 줄이 있으면 덮어쓴다) */
    default void markAsked(MlbAsk.Subject subject, String askKey, Instant at) {
        MlbAsk ask = findBySubjectAndAskKey(subject, askKey).orElseGet(() -> new MlbAsk(subject, askKey));
        ask.askedAt(at);
        save(ask);
    }
}
