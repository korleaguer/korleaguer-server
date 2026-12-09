package com.korleaguer.member;

import com.korleaguer.domain.AdminAudit;
import com.korleaguer.domain.AdminAuditRepository;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.security.web.util.matcher.RequestMatcher;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.time.Clock;
import java.util.Set;

/**
 * 관리자 작업 기록(이슈 #526). /api/admin/**로 들어온 바꾸는 요청(GET·HEAD·OPTIONS가 아닌 것)을 응답을 낸 뒤 admin_audit 표에
 * 한 줄씩 남긴다: 계정 번호, 시각, 메서드, 주소(쿼리 문자열 포함), 응답 코드, 컨트롤러가 붙인 설명({@link AdminAudit#DETAIL}).
 * <p>
 * 관리자 컨트롤러가 어느 모듈에 있든(수집은 batch, 회원은 member) 주소만 /api/admin/** 아래에 두면 저절로 남는다. 부를 것이 없어
 * 빠뜨릴 일이 없다. 이 필터는 Spring Security 다음에 돌아(필터 순서 기본값이 Security보다 뒤) 관리자로 통과한 요청만 남긴다.
 * 막힌 요청(401·403)은 남기지 않는다. 처리 중 예외로 끝난 요청도 응답 코드 500으로 남긴다.
 * 기록을 쓰다 실패해도 관리자 요청의 응답은 그대로 둔다(경고 로그만 남긴다). 작업은 이미 끝났기 때문이다.
 */
@Component
class AdminAuditFilter extends OncePerRequestFilter {

    /** 관리자 주소: /api/admin 자체와 그 아래. 보안 규칙(MemberSecurityConfig)도 이 값을 쓴다 */
    static final String ADMIN_PATHS = "/api/admin/**";

    /**
     * 보안 규칙과 같은 방식으로 관리자 주소인지 본다(주소를 풀어서 비교). 주소 글자로만 보면 '/api/%61dmin/…'처럼 퍼센트로 쓴
     * 요청이 권한 검사와 컨트롤러는 지나면서 기록에서만 빠진다(이슈 #538)
     */
    private static final RequestMatcher ADMIN = PathPatternRequestMatcher.withDefaults().matcher(ADMIN_PATHS);

    private static final Logger log = LoggerFactory.getLogger(AdminAuditFilter.class);
    private static final Set<String> READ_METHODS = Set.of("GET", "HEAD", "OPTIONS");

    private final AdminAuditRepository audits;
    private final Clock clock;

    AdminAuditFilter(AdminAuditRepository audits, Clock clock) {
        this.audits = audits;
        this.clock = clock;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return READ_METHODS.contains(request.getMethod()) || !ADMIN.matches(request);
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        boolean failed = true;
        try {
            chain.doFilter(request, response);
            failed = false;
        } finally {
            record(request, failed ? HttpServletResponse.SC_INTERNAL_SERVER_ERROR : response.getStatus());
        }
    }

    private void record(HttpServletRequest request, int status) {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null || !(authentication.getPrincipal() instanceof Long accountId)) {
            return; // Security가 막았어야 하는 요청. 여기까지 왔다면 남길 사람이 없다
        }
        String path = request.getQueryString() == null ? request.getRequestURI()
                : request.getRequestURI() + "?" + request.getQueryString();
        Object detail = request.getAttribute(AdminAudit.DETAIL);
        try {
            audits.save(new AdminAudit(accountId, clock.instant(), request.getMethod(), path, status,
                    detail instanceof String text ? text : null));
        } catch (RuntimeException e) {
            log.warn("admin audit: could not record {} {} by account {} ({})", request.getMethod(), path, accountId,
                    status, e);
        }
    }
}
