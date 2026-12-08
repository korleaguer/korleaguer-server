package com.korleaguer.member;

import com.korleaguer.domain.Account;
import com.korleaguer.domain.AccountRepository;
import org.springframework.session.FindByIndexNameSessionRepository;
import org.springframework.session.Session;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.Optional;

/**
 * 탈퇴(이슈 #522). 되돌릴 수 없다(확인 창은 웹이 띄운다).
 * <ol>
 *   <li>계정을 지운다. 내 선수(account_player)도 함께 지워진다.</li>
 *   <li>그 계정으로 로그인한 모든 기기의 세션을 지운다. 세션에 적어 둔 계정 번호 색인({@link AccountSession})으로 찾는다.</li>
 *   <li>공급자 앱 연결을 끊는다({@link ProviderUnlink}). 앞의 둘이 끝난 뒤라 실패해도 탈퇴는 끝나 있다.</li>
 * </ol>
 * 계정 줄을 잠그고 읽어 지우므로 탈퇴가 겹쳐도(두 번 누름) 한쪽만 계정을 지우고 연결을 끊는다. 늦은 쪽은 계정을 못 찾아 세션만 지운다.
 */
@Service
class AccountWithdrawal {

    private final AccountRepository accounts;
    private final FindByIndexNameSessionRepository<? extends Session> sessions;
    private final ProviderUnlink unlink;
    private final TransactionTemplate transactions;

    AccountWithdrawal(AccountRepository accounts, FindByIndexNameSessionRepository<? extends Session> sessions,
                      ProviderUnlink unlink, TransactionTemplate transactions) {
        this.accounts = accounts;
        this.sessions = sessions;
        this.unlink = unlink;
        this.transactions = transactions;
    }

    void withdraw(long accountId) {
        Optional<Account> account = transactions.execute(status -> {
            Optional<Account> found = accounts.findByIdForUpdate(accountId);
            found.ifPresent(accounts::delete);
            return found;
        });
        sessions.findByPrincipalName(Long.toString(accountId)).keySet().forEach(sessions::deleteById);
        account.ifPresent(found -> unlink.unlink(accountId, found.getProvider(), found.getProviderSubject()));
    }
}
