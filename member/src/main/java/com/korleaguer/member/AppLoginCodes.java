package com.korleaguer.member;

import com.korleaguer.domain.AppLoginCode;
import com.korleaguer.domain.AppLoginCodeRepository;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Optional;

/**
 * 앱 로그인을 웹뷰로 넘기는 한 번 쓰는 코드(이슈 #524).
 * <p>
 * 앱은 시스템 로그인 창에서 로그인하고(구글이 웹뷰 안 로그인을 막는다), 그 창의 쿠키는 웹뷰와 나뉘어 있다. 그래서 로그인이 끝나면
 * 이 코드를 {@code korleaguer://auth?code=…}로 앱에 넘기고, 웹뷰가 웹 서버를 거쳐 {@code POST /api/login/app-code}로 코드를 로그인
 * 세션으로 바꾼다. 코드는 {@link #LIFETIME} 뒤 만료되고, 한 번 바꾸면 지운다. DB에는 코드의 SHA-256만 둔다.
 */
@Component
class AppLoginCodes {

    /** 코드를 쓸 수 있는 시간. 앱이 시스템 창을 닫고 웹뷰를 여는 데 몇 초면 된다 */
    static final Duration LIFETIME = Duration.ofSeconds(60);

    private static final int CODE_BYTES = 32;

    private final AppLoginCodeRepository codes;
    private final Clock clock;
    private final SecureRandom random = new SecureRandom();

    AppLoginCodes(AppLoginCodeRepository codes, Clock clock) {
        this.codes = codes;
        this.clock = clock;
    }

    /** 이 계정으로 로그인하는 코드를 만든다. 주소에 그대로 넣을 수 있는 글자(base64url, 43자)다 */
    String issue(long accountId) {
        Instant now = clock.instant();
        codes.deleteExpired(now);
        byte[] bytes = new byte[CODE_BYTES];
        random.nextBytes(bytes);
        String code = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        codes.save(new AppLoginCode(hash(code), accountId, now.plus(LIFETIME)));
        return code;
    }

    /**
     * 코드를 쓰고 그 계정 번호를 돌려준다. 없거나, 만료됐거나, 이미 썼으면 비어 있다. 만료된 코드도 이때 지운다.
     * 같은 코드를 동시에 두 번 바꾸려 해도 한쪽만 계정 번호를 받는다(지운 줄이 1인 쪽).
     */
    Optional<Long> redeem(String code) {
        String hash = hash(code);
        Optional<AppLoginCode> found = codes.findById(hash);
        if (found.isEmpty() || codes.deleteByCodeHash(hash) != 1 || !found.get().usableAt(clock.instant())) {
            return Optional.empty();
        }
        return Optional.of(found.get().getAccountId());
    }

    private static String hash(String code) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(code.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
