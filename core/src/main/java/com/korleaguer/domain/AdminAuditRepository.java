package com.korleaguer.domain;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface AdminAuditRepository extends JpaRepository<AdminAudit, Long> {

    /** 최근 관리자 작업 다섯 개(늦은 순) */
    List<AdminAudit> findTop5ByOrderByCreatedAtDescIdDesc();
}
