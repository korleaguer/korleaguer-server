package com.korleaguer.domain;

import org.springframework.data.jpa.repository.JpaRepository;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface IngestLogRepository extends JpaRepository<IngestLog, Long> {

    /** 늦게 시작한 순으로 50개(관리자 수집 기록) */
    List<IngestLog> findTop50ByOrderByStartedAtDescIdDesc();

    /** 가장 최근에 시작한 수집(관리자 대시보드) */
    Optional<IngestLog> findFirstByOrderByStartedAtDescIdDesc();

    /** 그 결과로 끝난 가장 최근 수집(관리자 대시보드의 마지막 성공) */
    Optional<IngestLog> findFirstByStatusOrderByStartedAtDescIdDesc(IngestStatus status);

    /** since 뒤에 시작해 그 결과들로 끝난 수집 다섯 개(늦은 순, 관리자 대시보드의 최근 실패) */
    List<IngestLog> findTop5ByStatusInAndStartedAtGreaterThanEqualOrderByStartedAtDescIdDesc(
            Collection<IngestStatus> statuses, Instant since);
}
