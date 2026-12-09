package com.korleaguer.member;

import com.korleaguer.domain.Account;
import com.korleaguer.domain.AccountRepository;
import com.korleaguer.domain.Player;
import com.korleaguer.domain.PlayerRepository;
import org.jspecify.annotations.Nullable;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.session.FindByIndexNameSessionRepository;
import org.springframework.session.Session;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 관리자의 회원 관리(이슈 #528): 목록·한 명 보기, 로그인 끊기, 대리 탈퇴, 관리자 지정·해제.
 * <p>
 * 막는 것(409):
 * <ul>
 *   <li>자기 자신의 세션 끊기·대리 탈퇴·관리자 해제. 자기 계정은 로그아웃·탈퇴로 하고, 관리자가 스스로 권한을 잃지 않게 한다.</li>
 *   <li>관리자 계정의 대리 탈퇴. 먼저 관리자를 해제해야 한다(실수로 관리자를 지우지 않게). 지정과 겹쳐도 지워지지 않게
 *       잠근 뒤 다시 본다({@link AccountWithdrawal}).</li>
 *   <li>마지막 관리자 해제. 요청한 사람은 관리자이고 자기 자신은 해제할 수 없으므로 해제한 뒤에도 요청한 사람이 남는다.
 *       관리자 둘이 서로를 동시에 해제하는 경우는, 관리자 계정 줄을 모두 잠그고 요청한 사람이 아직 관리자인지 다시 봐서 막는다
 *       (늦은 쪽은 기다렸다가 not-admin으로 막힌다).</li>
 * </ul>
 * 로그인 세션 수는 Spring Session 표에서 계정 번호 색인(PRINCIPAL_NAME, {@link AccountSession}이 적는다)으로 센다.
 * 끝난 세션은 정리 작업이 지우기 전까지 남아 있어 만료 시각으로도 거른다.
 */
@Service
class MemberAdministration {

    /** 목록 한 쪽의 회원 수 */
    static final int PAGE_SIZE = 50;

    /** 목록의 마지막 쪽 번호(50만 명). 넘으면 400이다. 아주 큰 번호는 건너뛸 줄 수가 int를 넘어 DB 조회가 깨진다(이슈 #543) */
    static final int MAX_PAGE = 10_000;

    /** 목록에 보이는 공급자 회원번호 앞 글자 수 */
    static final int SUBJECT_HINT = 4;

    private final AccountRepository accounts;
    private final PlayerRepository players;
    private final NamedParameterJdbcTemplate jdbc;
    private final FindByIndexNameSessionRepository<? extends Session> sessions;
    private final AccountWithdrawal withdrawal;
    private final Clock clock;

    MemberAdministration(AccountRepository accounts, PlayerRepository players, NamedParameterJdbcTemplate jdbc,
                         FindByIndexNameSessionRepository<? extends Session> sessions, AccountWithdrawal withdrawal,
                         Clock clock) {
        this.accounts = accounts;
        this.players = players;
        this.jdbc = jdbc;
        this.sessions = sessions;
        this.withdrawal = withdrawal;
        this.clock = clock;
    }

    @Transactional(readOnly = true)
    AdminMembers list(Account.@Nullable Provider provider, Account.@Nullable Role role, int page) {
        PageRequest request = PageRequest.of(Math.max(page, 0), PAGE_SIZE,
                Sort.by(Sort.Order.desc("createdAt"), Sort.Order.desc("id")));
        Page<Account> found = accounts.search(provider, role, request);
        List<Long> ids = found.stream().map(Account::getId).toList();
        Map<Long, Integer> playerCounts = countBy(
                "select account_id as id, count(*) as n from account_player where account_id in (:ids) group by account_id",
                ids, Long::valueOf);
        Map<Long, Integer> sessionCounts = sessionCounts(ids);
        List<AdminMembers.Member> members = found.stream()
                .map(a -> member(a, playerCounts.getOrDefault(a.getId(), 0), sessionCounts.getOrDefault(a.getId(), 0)))
                .toList();
        return new AdminMembers(members, request.getPageNumber(), found.getTotalPages(), found.getTotalElements());
    }

    @Transactional(readOnly = true)
    Optional<AdminMembers.Detail> find(long actorId, long accountId) {
        return accounts.findById(accountId).map(account -> {
            List<AdminMembers.LoginSession> loginSessions = loginSessions(accountId);
            List<Long> playerIds = account.getPlayerIds();
            Map<Long, Player> byId = players.findAllById(playerIds).stream()
                    .collect(Collectors.toMap(Player::getId, Function.identity()));
            List<AdminMembers.PlayerName> names = playerIds.stream()
                    .map(byId::get)
                    .filter(Objects::nonNull)
                    .map(p -> new AdminMembers.PlayerName(p.getId(), p.getNameKo()))
                    .toList();
            return new AdminMembers.Detail(member(account, playerIds.size(), loginSessions.size()), names, loginSessions,
                    accountId == actorId);
        });
    }

    /** 그 계정의 모든 로그인 세션을 지우고, 지운 수를 준다. 그 계정의 모든 기기가 다음 요청부터 로그인하지 않은 상태가 된다 */
    int disconnect(long actorId, long accountId) {
        Account account = existing(accountId);
        if (account.getId() == actorId) {
            throw new AdminMemberRejected(HttpStatus.CONFLICT, AdminMemberRejected.SELF);
        }
        var found = sessions.findByPrincipalName(Long.toString(accountId)).keySet();
        found.forEach(sessions::deleteById);
        return found.size();
    }

    /**
     * 관리자 대리 탈퇴: 사람이 스스로 탈퇴할 때와 같은 일({@link AccountWithdrawal})을 한다. 계정·내 선수를 지우고, 모든 세션을 지우고,
     * 카카오 계정이면 앱 연결을 끊는다. 되돌릴 수 없다. 지운 계정의 공급자를 준다(작업 기록 설명)
     */
    Account.Provider withdraw(long actorId, long accountId) {
        Account account = existing(accountId);
        if (account.getId() == actorId) {
            throw new AdminMemberRejected(HttpStatus.CONFLICT, AdminMemberRejected.SELF);
        }
        withdrawal.withdrawByAdmin(accountId);
        return account.getProvider();
    }

    /** 관리자로 지정하거나 해제한다. 이미 그 역할이면 그대로 둔다 */
    @Transactional
    void changeRole(long actorId, long accountId, Account.Role role) {
        List<Account> admins = accounts.findByRoleForUpdate(Account.Role.ADMIN);
        if (admins.stream().noneMatch(a -> a.getId() == actorId)) {
            // 이 요청이 권한 검사를 지난 뒤 다른 관리자가 이 사람을 해제했다
            throw new AdminMemberRejected(HttpStatus.CONFLICT, AdminMemberRejected.NOT_ADMIN);
        }
        // 그 계정 줄도 잠근다. 대리 탈퇴가 먼저 지웠으면 여기서 404다(AccountWithdrawal과 같은 순서로 잠근다)
        Account account = accounts.findByIdForUpdate(accountId)
                .orElseThrow(() -> new AdminMemberRejected(HttpStatus.NOT_FOUND, AdminMemberRejected.NOT_FOUND));
        if (role == Account.Role.ADMIN) {
            account.grantAdmin();
            shortenSessions(accountId);
            return;
        }
        if (account.getId() == actorId) {
            throw new AdminMemberRejected(HttpStatus.CONFLICT, AdminMemberRejected.SELF);
        }
        account.revokeAdmin();
    }

    /**
     * 관리자가 된 계정이 90일로 로그인해 둔 세션(다른 기기 포함)을 관리자 기간({@link AccountSession#ADMIN})으로 줄인다(#551).
     * 마지막으로 쓴 때부터 다시 세므로, 이미 그 기간 넘게 쉰 세션은 바로 끝난다. 여기서 줄이지 않으면 그런 세션이 관리자 주소를
     * 한 번은 통과한다: 세션 필터가 '마지막으로 쓴 때'를 지금으로 바꾼 뒤라 {@link AdminOnly}는 얼마나 쉬었는지 모른다.
     * 해제할 때 다시 늘리지는 않는다(짧은 쪽이 안전하고, 다시 로그인하면 90일이 된다).
     */
    private void shortenSessions(long accountId) {
        long seconds = AccountSession.ADMIN.toSeconds();
        jdbc.update("update SPRING_SESSION set MAX_INACTIVE_INTERVAL = :seconds, EXPIRY_TIME = LAST_ACCESS_TIME + :millis"
                        + " where PRINCIPAL_NAME = :name and MAX_INACTIVE_INTERVAL > :seconds",
                new MapSqlParameterSource("name", Long.toString(accountId))
                        .addValue("seconds", seconds).addValue("millis", seconds * 1000));
    }

    private Account existing(long accountId) {
        return accounts.findById(accountId)
                .orElseThrow(() -> new AdminMemberRejected(HttpStatus.NOT_FOUND, AdminMemberRejected.NOT_FOUND));
    }

    private Map<Long, Integer> sessionCounts(List<Long> ids) {
        return countBy("select PRINCIPAL_NAME as id, count(*) as n from SPRING_SESSION"
                        + " where PRINCIPAL_NAME in (:ids) and EXPIRY_TIME > :now group by PRINCIPAL_NAME",
                ids.stream().map(String::valueOf).toList(), Long::valueOf);
    }

    /** 계정 번호마다 센 수. 목록이 비면 묻지 않는다 */
    private Map<Long, Integer> countBy(String sql, List<?> ids, Function<String, Long> toAccountId) {
        Map<Long, Integer> counts = new HashMap<>();
        if (ids.isEmpty()) {
            return counts;
        }
        MapSqlParameterSource params = new MapSqlParameterSource("ids", ids).addValue("now", clock.millis());
        jdbc.query(sql, params, row -> {
            counts.put(toAccountId.apply(row.getString("id")), row.getInt("n"));
        });
        return counts;
    }

    private List<AdminMembers.LoginSession> loginSessions(long accountId) {
        return jdbc.query("select CREATION_TIME, LAST_ACCESS_TIME, EXPIRY_TIME from SPRING_SESSION"
                        + " where PRINCIPAL_NAME = :name and EXPIRY_TIME > :now order by LAST_ACCESS_TIME desc",
                new MapSqlParameterSource("name", Long.toString(accountId)).addValue("now", clock.millis()),
                (row, i) -> new AdminMembers.LoginSession(Instant.ofEpochMilli(row.getLong("CREATION_TIME")),
                        Instant.ofEpochMilli(row.getLong("LAST_ACCESS_TIME")),
                        Instant.ofEpochMilli(row.getLong("EXPIRY_TIME"))));
    }

    private static AdminMembers.Member member(Account account, int playerCount, int sessionCount) {
        return new AdminMembers.Member(account.getId(), account.getProvider().name(), hint(account.getProviderSubject()),
                account.getRole().name(), account.getCreatedAt(), account.getLastLoginAt(), playerCount, sessionCount);
    }

    /** 회원번호 앞 네 글자와 '…'. 네 글자 이하면 첫 글자만 보인다(짧은 번호를 통째로 내보내지 않게) */
    static String hint(String subject) {
        int shown = subject.length() > SUBJECT_HINT ? SUBJECT_HINT : Math.min(1, subject.length());
        return subject.substring(0, shown) + "…";
    }
}
