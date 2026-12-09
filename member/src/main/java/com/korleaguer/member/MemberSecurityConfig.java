package com.korleaguer.member;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.oauth2.client.registration.InMemoryClientRegistrationRepository;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.HttpStatusEntryPoint;
import org.springframework.security.web.authentication.logout.HttpStatusReturningLogoutSuccessHandler;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.session.web.http.DefaultCookieSerializer;

/**
 * 로그인과 로그인 상태 확인(이슈 #514).
 * <ul>
 *   <li>로그인이 필요한 주소는 {@code /api/me/**}(로그인 상태·내 선수)와 {@code /api/admin/**}(관리자, 이슈 #526)다.
 *       로그인하지 않았으면 401, 관리자 주소에 관리자가 아닌 계정이 오면 403({@link AdminOnly}). 나머지 주소는 모두 지금처럼
 *       로그인 없이 열려 있다(스크립트용 관리 주소 /admin/**은 지금처럼 관리 토큰이 막는다).</li>
 *   <li>관리자 주소의 바꾸는 요청은 모두 작업 기록에 남는다({@link AdminAuditFilter}).</li>
 *   <li>로그인: {@code /oauth2/authorization/kakao} → 공급자 → {@code /login/oauth2/code/kakao}. 공급자 키가 없으면 이 두 주소가 없다.</li>
 *   <li>로그아웃: {@code POST /api/me/logout} → 204. 세션을 지운다.</li>
 *   <li>탈퇴: {@code DELETE /api/me} → 204. 계정과 그 계정의 모든 세션을 지운다({@link AccountWithdrawal}).</li>
 *   <li>앱 로그인(이슈 #524·#531): 시작 주소에 {@code ?app=1&challenge=…}을 붙이면({@link AppLoginStart}) 끝날 때 홈 대신
 *       {@code korleaguer://auth?code=…}로 보내고(실패면 {@code ?error=login_failed}), 웹 서버가 {@code POST /api/login/app-code}로
 *       그 코드와 verifier를 세션으로 바꾼다({@link AppLoginController}).</li>
 * </ul>
 * 바깥(Caddy)에는 로그인 두 주소만 열고, 나머지는 지금처럼 웹 서버만 부른다. 그래서 다른 사이트가 사용자의 브라우저로
 * 이 API에 요청을 보낼 길이 없어 CSRF 토큰을 쓰지 않는다. 로그인 두 주소는 공급자 표준의 state·nonce 값이 같은 공격을 막는다.
 */
@Configuration
@EnableConfigurationProperties(LoginProperties.class)
class MemberSecurityConfig {

    @Bean
    LoginClients loginClients(LoginProperties properties) {
        return LoginClients.from(properties);
    }

    /**
     * 로그인 세션 쿠키(kl_session). 자바스크립트가 읽지 못하고(HttpOnly), https로만 가고(Secure), 다른 사이트에서 시작한 요청에는
     * 붙지 않는다(SameSite=Lax. 공급자에서 돌아오는 이동은 주소창 이동이라 붙는다). 수명은 로그인한 세션과 같은 90일이다.
     * Boot도 server.servlet.session.cookie.*로 만들어 주지만 그 값은 실제 웹 서버가 뜰 때만 읽혀 테스트에서는 다른 쿠키가
     * 나간다. 그래서 여기서 직접 만든다(이 빈이 있으면 Boot의 것은 만들어지지 않는다).
     */
    @Bean
    DefaultCookieSerializer sessionCookie(LoginProperties properties) {
        DefaultCookieSerializer cookie = new DefaultCookieSerializer();
        cookie.setCookieName("kl_session");
        cookie.setCookiePath("/");
        cookie.setUseHttpOnlyCookie(true);
        cookie.setUseSecureCookie(properties.secureCookie());
        cookie.setSameSite("Lax");
        cookie.setCookieMaxAge((int) AccountSession.LOGGED_IN.toSeconds());
        return cookie;
    }

    @Bean
    SecurityFilterChain securityFilterChain(HttpSecurity http, LoginClients clients, AccountSession accountSession,
                                            LoginSuccessHandler loginSuccess, LoginProperties properties,
                                            AdminOnly adminOnly) {
        http
                .csrf(AbstractHttpConfigurer::disable)
                // 응답 머리글(캐시 금지 등)을 더하지 않는다. 지금 응답과 똑같이 둔다(웹 서버가 받아 다시 그린다)
                .headers(AbstractHttpConfigurer::disable)
                // 로그인하지 않은 /api/me 요청을 세션에 기억해 두지 않는다(그러면 요청마다 세션이 생긴다)
                .requestCache(AbstractHttpConfigurer::disable)
                .formLogin(AbstractHttpConfigurer::disable)
                .httpBasic(AbstractHttpConfigurer::disable)
                .securityContext(context -> context.securityContextRepository(accountSession))
                .authorizeHttpRequests(requests -> requests
                        .requestMatchers(AdminAuditFilter.ADMIN_PATHS).access(adminOnly)
                        .requestMatchers("/api/me", "/api/me/**").authenticated()
                        .anyRequest().permitAll())
                .exceptionHandling(errors -> errors
                        .authenticationEntryPoint(new HttpStatusEntryPoint(HttpStatus.UNAUTHORIZED))
                        // 로그인했지만 관리자가 아니다. 기본 처리기는 오류 화면으로 넘기므로 본문 없이 상태만 준다
                        .accessDeniedHandler((request, response, denied) -> response.setStatus(HttpStatus.FORBIDDEN.value())))
                .logout(logout -> logout
                        .logoutRequestMatcher(PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.POST, "/api/me/logout"))
                        .logoutSuccessHandler(new HttpStatusReturningLogoutSuccessHandler(HttpStatus.NO_CONTENT)));
        if (!clients.registrations().isEmpty()) {
            InMemoryClientRegistrationRepository registrations = new InMemoryClientRegistrationRepository(clients.registrations());
            http.oauth2Login(login -> login
                    .clientRegistrationRepository(registrations)
                    .authorizationEndpoint(start -> start.authorizationRequestResolver(new AppLoginStart(registrations)))
                    .authorizedClientRepository(new NoAuthorizedClients())
                    .successHandler(loginSuccess)
                    // 실패 예외를 세션에 넣지 않고 안내 주소로만 보낸다. 기본 처리기는 예외를 세션에 넣어 DB 세션에 직렬화한다.
                    // 앱이 시작한 로그인이면 앱 주소로 보내 시스템 로그인 창을 닫는다(취소해도 여기로 온다)
                    .failureHandler((request, response, failure) -> response.sendRedirect(AppLoginStart.takeAppLogin(request) != null
                            ? LoginSuccessHandler.APP_RETURN + "?error=login_failed"
                            : properties.pageUrl("/?login=failed"))));
        }
        return http.build();
    }
}
