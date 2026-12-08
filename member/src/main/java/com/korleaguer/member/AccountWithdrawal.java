package com.korleaguer.member;

import com.korleaguer.domain.Account;
import com.korleaguer.domain.AccountRepository;
import org.springframework.session.FindByIndexNameSessionRepository;
import org.springframework.session.Session;
import org.springframework.stereotype.Service;

import java.util.Optional;

/**
 * 탈퇴(이슈 #522). 되돌릴 수 없다(확인 창은 웹이 띄운다).
 * <ol>
 *   <li>계정을 지운다. 내 선수(account_player)도 함께 지워진다.</li>
 *   <li>그 계정으로 로그인한 모든 기기의 세션을 지운다. 세션에 적어 둔 계정 번호 색인({@link AccountSession})으로 찾는다.</li>
 *   <li>공급자 앱 연결을 끊는다({@link ProviderUnlink}). 앞의 둘이 끝난 뒤라 실패해도 탈퇴는 끝나 있다.</li>
 * </ol>
 * 계정이 이미 없으면(두 번 누름) 세션만 지운다.
 */
@Service
class AccountWithdrawal {

    private final AccountRepository accounts;
    private final FindByIndexNameSessionRepository<? extends Session> sessions;
    private final ProviderUnlink unlink;

    AccountWithdrawal(AccountRepository accounts, FindByIndexNameSessionRepository<? extends Session> sessions,
                      ProviderUnlink unlink) {
        this.accounts = accounts;
        this.sessions = sessions;
        this.unlink = unlink;
    }

    void withdraw(long accountId) {
        Optional<Account> account = accounts.findById(accountId);
        account.ifPresent(found -> accounts.deleteById(accountId));
        sessions.findByPrincipalName(Long.toString(accountId)).keySet().forEach(sessions::deleteById);
        account.ifPresent(found -> unlink.unlink(accountId, found.getProvider(), found.getProviderSubject()));
    }
}
