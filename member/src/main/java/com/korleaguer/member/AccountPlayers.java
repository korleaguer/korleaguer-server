package com.korleaguer.member;

import com.korleaguer.domain.Account;
import com.korleaguer.domain.AccountRepository;
import com.korleaguer.domain.Player;
import com.korleaguer.domain.PlayerRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 로그인한 사람의 내 선수(이슈 #520). 웹이 쿠키의 내 선수와 이 목록을 맞춘다(처음 로그인 때는 서버 목록 뒤에 쿠키에만 있는
 * 선수를 붙여 저장한다). 계정이 없어졌으면(탈퇴 뒤 남은 쿠키) 빈 값을 돌려준다.
 */
@Service
class AccountPlayers {

    private final AccountRepository accounts;
    private final PlayerRepository players;

    AccountPlayers(AccountRepository accounts, PlayerRepository players) {
        this.accounts = accounts;
        this.players = players;
    }

    @Transactional(readOnly = true)
    Optional<List<Long>> find(long accountId) {
        return accounts.findById(accountId).map(Account::getPlayerIds);
    }

    /** 받는 목록 길이의 상한. 겹침을 빼기 전 길이라 한도(20)보다 넉넉히 두되, 선수 표 조회가 터무니없이 길어지지 않게 한다 */
    static final int MAX_REQUESTED = 100;

    /**
     * 내 선수를 이 목록으로 통째로 바꾼다. 없는 선수 id는 건너뛰고(웹 쿠키에 지워진 선수가 남아 있을 수 있다), 겹치면 처음 것만 남긴다.
     * 같은 계정의 저장이 겹치면(별을 빠르게 두 번 누름) 계정 줄을 잠가 차례로 돌린다. 나중에 끝난 쪽 목록이 남는다.
     *
     * @throws MyPlayersRejected 받은 목록이 {@link #MAX_REQUESTED}개를 넘거나, 남은 선수가 {@link Account#MAX_PLAYERS}명을 넘을 때
     */
    @Transactional
    Optional<List<Long>> replace(long accountId, List<Long> playerIds) {
        if (playerIds.size() > MAX_REQUESTED) {
            throw new MyPlayersRejected("playerIds must be at most " + MAX_REQUESTED + " entries: " + playerIds.size());
        }
        Optional<Account> found = accounts.findByIdForUpdate(accountId);
        found.ifPresent(account -> {
            Set<Long> known = players.findAllById(playerIds).stream().map(Player::getId).collect(Collectors.toSet());
            try {
                account.replacePlayers(playerIds.stream().filter(known::contains).toList());
            } catch (IllegalArgumentException tooMany) {
                throw new MyPlayersRejected(tooMany.getMessage());
            }
        });
        return found.map(Account::getPlayerIds);
    }
}
