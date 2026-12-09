package com.korleaguer.member;

import com.korleaguer.domain.Account;
import com.korleaguer.domain.AccountRepository;
import org.springframework.http.HttpStatus;
import org.springframework.session.FindByIndexNameSessionRepository;
import org.springframework.session.Session;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;
import java.util.Optional;
import java.util.function.BiConsumer;

/**
 * 탈퇴(이슈 #522). 되돌릴 수 없다(확인 창은 웹이 띄운다).
 * <ol>
 *   <li>계정을 지운다. 내 선수(account_player)도 함께 지워진다.</li>
 *   <li>그 계정으로 로그인한 모든 기기의 세션을 지운다. 세션에 적어 둔 계정 번호 색인({@link AccountSession})으로 찾는다.</li>
 *   <li>공급자 앱 연결을 끊는다({@link ProviderUnlink}). 앞의 둘이 끝난 뒤라 실패해도 탈퇴는 끝나 있다.</li>
 * </ol>
 * 관리자 계정 줄을 모두 잠근 뒤 그 계정 줄을 잠그고 읽어, 막을지 본 다음 지운다(이슈 #543).
 * <ul>
 *   <li>탈퇴가 겹쳐도(두 번 누름) 한쪽만 계정을 지우고 연결을 끊는다. 늦은 쪽은 계정을 못 찾아 세션만 지운다.</li>
 *   <li>관리자 지정·해제({@link MemberAdministration#changeRole})도 관리자 줄을 먼저 잠그므로 둘은 차례로 돈다. 그래서 대리 탈퇴와
 *       관리자 지정이 겹쳐도 지정이 먼저 끝났으면 탈퇴가 막히고, 탈퇴가 먼저 끝났으면 지정이 계정을 못 찾는다.
 *       잠그는 순서(관리자 줄 → 그 계정 줄)가 같아 서로 엇갈려 멈추지 않는다.</li>
 * </ul>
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

    /** 스스로 탈퇴. 마지막 관리자는 막는다(409 last-admin). 다시 지정할 사람이 없어지기 때문이다 */
    void withdraw(long accountId) {
        withdraw(accountId, (account, admins) -> {
            if (account.isAdmin() && admins.size() <= 1) {
                throw new AdminMemberRejected(HttpStatus.CONFLICT, AdminMemberRejected.LAST_ADMIN);
            }
        });
    }

    /** 관리자의 대리 탈퇴. 관리자 계정은 막는다(409 admin-target, 먼저 해제한다). 계정이 이미 없으면 세션만 지운다 */
    void withdrawByAdmin(long accountId) {
        withdraw(accountId, (account, admins) -> {
            if (account.isAdmin()) {
                throw new AdminMemberRejected(HttpStatus.CONFLICT, AdminMemberRejected.ADMIN_TARGET);
            }
        });
    }

    /** refuse가 잠근 계정과 잠근 관리자 목록을 보고 막으려면 예외를 던진다. 그러면 아무것도 지우지 않는다 */
    private void withdraw(long accountId, BiConsumer<Account, List<Account>> refuse) {
        Optional<Account> account = transactions.execute(status -> {
            List<Account> admins = accounts.findByRoleForUpdate(Account.Role.ADMIN);
            Optional<Account> found = accounts.findByIdForUpdate(accountId);
            found.ifPresent(a -> {
                refuse.accept(a, admins);
                accounts.delete(a);
            });
            return found;
        });
        sessions.findByPrincipalName(Long.toString(accountId)).keySet().forEach(sessions::deleteById);
        account.ifPresent(found -> unlink.unlink(accountId, found.getProvider(), found.getProviderSubject()));
    }
}
