package com.korleaguer.member;

import com.korleaguer.domain.Account;
import com.korleaguer.domain.AccountRepository;
import com.korleaguer.domain.Player;
import com.korleaguer.domain.PlayerRepository;
import com.korleaguer.support.CommittedDbTest;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.session.FindByIndexNameSessionRepository;
import org.springframework.session.Session;
import org.springframework.session.SessionRepository;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.Base64;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.LongStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 로그인한 사람의 내 선수 저장·읽기(이슈 #520). 실제 필터·세션 저장소·DB를 지난다.
 * 로그인은 공급자 흐름(LoginFlowTest가 본다) 대신, 로그인이 끝난 뒤와 같은 세션(계정 번호 하나)을 세션 저장소에 직접 만든다.
 * 저장이 실제로 되는지가 핵심이라 되돌리지 않는 DB를 쓴다. 계정·세션 표는 샘플 줄이 없어 통째로 비운다.
 */
@CommittedDbTest
@AutoConfigureMockMvc
class MyPlayersTest {

    /** 샘플 선수가 모자랄 때 이 클래스가 만드는 선수 이름 앞부분. 샘플과 겹치지 않는다 */
    private static final String TEST_PLAYER = "내선수시험";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private AccountRepository accounts;

    @Autowired
    private PlayerRepository players;

    @Autowired
    private SessionRepository<? extends Session> sessions;

    @Autowired
    private JdbcTemplate jdbc;

    private List<Long> sampleIds;

    @BeforeEach
    void clear() {
        accounts.deleteAll();
        jdbc.update("delete from SPRING_SESSION");
        sampleIds = players.findAll().stream().map(Player::getId).sorted().toList();
        assertThat(sampleIds).as("샘플 선수가 셋 이상 있어야 순서를 볼 수 있다").hasSizeGreaterThanOrEqualTo(3);
    }

    /** 계정을 지우면 그 내 선수도 지워진다. 이 클래스가 만든 선수(샘플보다 많이 필요할 때)도 지운다 */
    @AfterEach
    void removeOwnRows() {
        accounts.deleteAll();
        jdbc.update("delete from player where name_ko like ?", TEST_PLAYER + "%");
    }

    @Test
    @DisplayName("처음에는 내 선수가 비어 있다")
    void emptyAtFirst() throws Exception {
        // given
        Cookie me = signedIn(newAccount("first"));

        // when // then
        mockMvc.perform(get("/api/me/players").cookie(me))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.playerIds").isEmpty());
    }

    @Test
    @DisplayName("저장한 순서 그대로 저장되고, 다시 읽어도 그 순서다")
    void keepsOrder() throws Exception {
        // given
        Cookie me = signedIn(newAccount("order"));
        List<Long> order = List.of(sampleIds.get(2), sampleIds.get(0), sampleIds.get(1));

        // when
        save(me, order).andExpect(status().isOk()).andExpect(jsonPath("$.playerIds").value(asInts(order)));

        // then
        mockMvc.perform(get("/api/me/players").cookie(me)).andExpect(jsonPath("$.playerIds").value(asInts(order)));
    }

    @Test
    @DisplayName("다시 저장하면 앞 목록을 통째로 바꾼다(빼기·순서 바꾸기)")
    void replacesWholeList() throws Exception {
        // given
        Cookie me = signedIn(newAccount("replace"));
        save(me, List.of(sampleIds.get(0), sampleIds.get(1), sampleIds.get(2)));

        // when
        save(me, List.of(sampleIds.get(1), sampleIds.get(0)));

        // then
        mockMvc.perform(get("/api/me/players").cookie(me))
                .andExpect(jsonPath("$.playerIds").value(asInts(List.of(sampleIds.get(1), sampleIds.get(0)))));
        assertThat(jdbc.queryForObject("select count(*) from account_player", Integer.class)).isEqualTo(2);
    }

    @Test
    @DisplayName("겹치는 선수는 처음 것만, 없는 선수 id는 건너뛰고 저장한다")
    void dropsDuplicatesAndUnknownPlayers() throws Exception {
        // given
        Cookie me = signedIn(newAccount("clean"));
        long unknown = sampleIds.getLast() + 1_000_000;

        // when // then
        save(me, List.of(sampleIds.get(1), unknown, sampleIds.get(0), sampleIds.get(1)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.playerIds").value(asInts(List.of(sampleIds.get(1), sampleIds.get(0)))));
    }

    @Test
    @DisplayName("겹친 것을 빼고 20명을 넘으면 400이고, 앞 목록은 그대로다")
    void rejectsMoreThanTwenty() throws Exception {
        // given
        long accountId = newAccount("many");
        Cookie me = signedIn(accountId);
        save(me, List.of(sampleIds.get(0)));
        List<Long> many = morePlayers(Account.MAX_PLAYERS + 1);

        // when // then
        save(me, many).andExpect(status().isBadRequest()).andExpect(jsonPath("$.error").exists());
        mockMvc.perform(get("/api/me/players").cookie(me))
                .andExpect(jsonPath("$.playerIds").value(asInts(List.of(sampleIds.get(0)))));
    }

    @Test
    @DisplayName("20명은 저장된다")
    void acceptsTwenty() throws Exception {
        // given
        Cookie me = signedIn(newAccount("twenty"));
        List<Long> twenty = morePlayers(Account.MAX_PLAYERS);

        // when // then
        save(me, twenty).andExpect(status().isOk()).andExpect(jsonPath("$.playerIds.length()").value(Account.MAX_PLAYERS));
    }

    @Test
    @DisplayName("받은 목록이 100개를 넘으면 겹친 것뿐이어도 선수를 찾기 전에 400이다")
    void rejectsHugeList() throws Exception {
        // given
        Cookie me = signedIn(newAccount("huge"));
        List<Long> repeated = java.util.Collections.nCopies(AccountPlayers.MAX_REQUESTED + 1, sampleIds.getFirst());

        // when // then
        save(me, repeated).andExpect(status().isBadRequest()).andExpect(jsonPath("$.error").exists());
        save(me, java.util.Collections.nCopies(AccountPlayers.MAX_REQUESTED, sampleIds.getFirst())).andExpect(status().isOk());
    }

    @Test
    @DisplayName("목록이 없거나 빈 칸이 있으면 400이다")
    void rejectsMissingList() throws Exception {
        // given
        Cookie me = signedIn(newAccount("bad"));

        // when // then
        mockMvc.perform(put("/api/me/players").cookie(me).contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isBadRequest());
        mockMvc.perform(put("/api/me/players").cookie(me).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"playerIds\":[" + sampleIds.getFirst() + ",null]}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("같은 계정이 동시에 여러 번 저장해도 모두 성공하고, 마지막 목록은 보낸 목록 하나와 같다")
    void concurrentSavesOfOneAccount() throws Exception {
        // given
        Cookie me = signedIn(newAccount("concurrent"));
        List<List<Long>> lists = List.of(
                List.of(sampleIds.get(0), sampleIds.get(1), sampleIds.get(2)),
                List.of(sampleIds.get(2)),
                List.of(sampleIds.get(1), sampleIds.get(0)));
        int rounds = 30;

        // when
        List<Integer> statuses;
        try (ExecutorService pool = Executors.newFixedThreadPool(6)) {
            List<Future<Integer>> results = new ArrayList<>();
            for (int i = 0; i < rounds; i++) {
                List<Long> list = lists.get(i % lists.size());
                results.add(pool.submit(() -> save(me, list).andReturn().getResponse().getStatus()));
            }
            statuses = new ArrayList<>();
            for (Future<Integer> result : results) {
                statuses.add(result.get());
            }
        }

        // then
        assertThat(statuses).containsOnly(200);
        List<Long> saved = jdbc.queryForList(
                "select player_id from account_player order by position", Long.class);
        assertThat(lists).contains(saved);
    }

    @Test
    @DisplayName("다른 계정의 내 선수와 섞이지 않는다")
    void accountsAreSeparate() throws Exception {
        // given
        Cookie first = signedIn(newAccount("a"));
        Cookie second = signedIn(newAccount("b"));

        // when
        save(first, List.of(sampleIds.get(0)));
        save(second, List.of(sampleIds.get(1)));

        // then
        mockMvc.perform(get("/api/me/players").cookie(first)).andExpect(jsonPath("$.playerIds").value(asInts(List.of(sampleIds.get(0)))));
        mockMvc.perform(get("/api/me/players").cookie(second)).andExpect(jsonPath("$.playerIds").value(asInts(List.of(sampleIds.get(1)))));
    }

    @Test
    @DisplayName("로그인하지 않으면 읽기·저장 모두 401이다")
    void needsLogin() throws Exception {
        // when // then
        mockMvc.perform(get("/api/me/players")).andExpect(status().isUnauthorized());
        mockMvc.perform(put("/api/me/players").contentType(MediaType.APPLICATION_JSON).content("{\"playerIds\":[]}"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("계정이 지워지면 남은 세션으로 불러도 401이고, 그 계정의 내 선수도 함께 지워진다")
    void deletedAccount() throws Exception {
        // given
        long accountId = newAccount("gone");
        Cookie me = signedIn(accountId);
        save(me, List.of(sampleIds.get(0), sampleIds.get(1)));

        // when
        jdbc.update("delete from account where id = ?", accountId);

        // then
        mockMvc.perform(get("/api/me/players").cookie(me)).andExpect(status().isUnauthorized());
        save(me, List.of(sampleIds.get(0))).andExpect(status().isUnauthorized());
        assertThat(jdbc.queryForObject("select count(*) from account_player", Integer.class)).isZero();
    }

    private long newAccount(String subject) {
        return accounts.save(new Account(Account.Provider.KAKAO, subject, Instant.now())).getId();
    }

    /** 로그인이 끝난 뒤와 같은 세션을 만들고 그 쿠키를 준다(LoginSuccessHandler·AccountSession이 적는 것과 같은 값) */
    private Cookie signedIn(long accountId) {
        String sessionId = saveSession(sessions, accountId);
        return new Cookie("kl_session", Base64.getEncoder().encodeToString(sessionId.getBytes(StandardCharsets.UTF_8)));
    }

    private static <S extends Session> String saveSession(SessionRepository<S> repository, long accountId) {
        S session = repository.createSession();
        session.setAttribute(AccountSession.ACCOUNT_ID, accountId);
        session.setAttribute(FindByIndexNameSessionRepository.PRINCIPAL_NAME_INDEX_NAME, Long.toString(accountId));
        session.setMaxInactiveInterval(LoginSuccessHandler.LOGGED_IN);
        repository.save(session);
        return session.getId();
    }

    private ResultActions save(Cookie me, List<Long> playerIds) throws Exception {
        String ids = playerIds.stream().map(String::valueOf).collect(Collectors.joining(","));
        return mockMvc.perform(put("/api/me/players").cookie(me).contentType(MediaType.APPLICATION_JSON)
                .content("{\"playerIds\":[" + ids + "]}"));
    }

    /**
     * n명의 서로 다른 선수 id. 샘플 선수가 모자라면 이 클래스용 선수를 더 만든다(테스트 뒤에 지운다).
     */
    private List<Long> morePlayers(int n) {
        List<Long> ids = new ArrayList<>(sampleIds.stream().limit(n).toList());
        LongStream.range(ids.size(), n).forEach(i -> ids.add(testPlayer(TEST_PLAYER + i)));
        return ids;
    }

    private long testPlayer(String name) {
        return players.findAll().stream().filter(p -> name.equals(p.getNameKo())).findFirst()
                .orElseGet(() -> players.save(new Player(name)))
                .getId();
    }

    /** JSON 숫자 목록과 견줄 기대값. jsonPath는 기대값의 클래스로 JSON을 바꿔 읽어, 바꿀 수 없는 목록(List.of)이면 읽지 못한다 */
    private static List<Integer> asInts(List<Long> ids) {
        return ids.stream().map(Long::intValue).collect(Collectors.toCollection(ArrayList::new));
    }
}
