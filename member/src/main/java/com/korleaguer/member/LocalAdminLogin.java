package com.korleaguer.member;

import com.korleaguer.domain.Account;
import com.korleaguer.domain.AccountRepository;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.net.InetAddress;
import java.time.Clock;

/**
 * 로컬 개발용 관리자 로그인(이슈 #526). 카카오·구글 키 없이 관리자 화면을 띄워 보려고 둔다.
 * {@code korleaguer.login.local-admin=true}일 때만 생기고, 그 값은 local 프로필 설정(application-local.properties)에만 있다.
 * 운영은 local 프로필로 뜨지 않으므로 이 주소가 없다. 혹시 켜져도 이 컴퓨터 안(루프백 주소)에서 온 요청만 받는다.
 * <ul>
 *   <li>뜰 때: 관리자 계정 하나(카카오, 회원번호 {@value #SUBJECT})를 만들어 둔다. 이미 있으면 관리자로만 맞춘다.</li>
 *   <li>{@code GET /dev/login/admin}: 그 계정으로 로그인한 세션을 만들고 로컬 웹의 /admin(korleaguer.login.local-admin-page)으로
 *       보낸다. 쿠키는 포트를 가리지 않아
 *       localhost:8080에서 받은 세션 쿠키가 localhost:3000 웹에도 간다.</li>
 * </ul>
 */
@RestController
@ConditionalOnProperty(name = "korleaguer.login.local-admin", havingValue = "true")
class LocalAdminLogin implements ApplicationRunner {

    static final String SUBJECT = "local-admin";

    private final AccountRepository accounts;
    private final AccountSession accountSession;
    private final String adminPage;
    private final Clock clock;

    LocalAdminLogin(AccountRepository accounts, AccountSession accountSession,
                    @Value("${korleaguer.login.local-admin-page:http://localhost:3000/admin}") String adminPage, Clock clock) {
        this.accounts = accounts;
        this.accountSession = accountSession;
        this.adminPage = adminPage;
        this.clock = clock;
    }

    @Override
    public void run(ApplicationArguments args) {
        adminAccount();
    }

    @GetMapping("/dev/login/admin")
    void login(HttpServletRequest request, HttpServletResponse response) throws IOException {
        if (!InetAddress.getByName(request.getRemoteAddr()).isLoopbackAddress()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        }
        SecurityContext context = SecurityContextHolder.getContextHolderStrategy().createEmptyContext();
        context.setAuthentication(AccountSession.authenticated(adminAccount()));
        if (request.getSession(false) != null) {
            request.changeSessionId(); // 로그인 전 세션 번호를 이어 쓰지 않는다(공급자 로그인과 같다)
        }
        accountSession.saveContext(context, request, response);
        request.getSession().setMaxInactiveInterval((int) LoginSuccessHandler.LOGGED_IN.toSeconds());
        response.sendRedirect(adminPage);
    }

    private long adminAccount() {
        Account account = accounts.findByProviderAndProviderSubject(Account.Provider.KAKAO, SUBJECT)
                .orElseGet(() -> new Account(Account.Provider.KAKAO, SUBJECT, clock.instant()));
        account.grantAdmin();
        return accounts.save(account).getId();
    }
}
