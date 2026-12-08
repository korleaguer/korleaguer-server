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

    /**
     * 내 선수를 이 목록으로 통째로 바꾼다. 없는 선수 id는 건너뛰고(웹 쿠키에 지워진 선수가 남아 있을 수 있다), 겹치면 처음 것만 남긴다.
     *
     * @throws IllegalArgumentException 남은 선수가 {@link Account#MAX_PLAYERS}명을 넘을 때
     */
    @Transactional
    Optional<List<Long>> replace(long accountId, List<Long> playerIds) {
        Optional<Account> found = accounts.findById(accountId);
        found.ifPresent(account -> {
            Set<Long> known = players.findAllById(playerIds).stream().map(Player::getId).collect(Collectors.toSet());
            account.replacePlayers(playerIds.stream().filter(known::contains).toList());
        });
        return found.map(Account::getPlayerIds);
    }
}
