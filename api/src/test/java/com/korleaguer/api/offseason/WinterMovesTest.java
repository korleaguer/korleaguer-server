package com.korleaguer.api.offseason;

import com.korleaguer.domain.NewsArticle;
import com.korleaguer.domain.NewsArticle.MoveKind;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Instant;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

/** 홈 '이번 겨울 이적 소식': 선수마다 최근 소식 한 건(종류·날짜·떠나는 팀·가는 팀)과 창에 보일 소식 */
class WinterMovesTest {

    /** 한국 12월 7일 오전 */
    private static final Instant NOW = Instant.parse("2026-12-07T01:00:00Z");

    /** 김하성 이동 기록(최신순): 11월 27일 디트로이트 계약, 11월 3일 애틀랜타에서 FA, 지난 9월 탬파베이에서 애틀랜타 */
    private static final List<WinterMoves.Moved> HA_MOVES = List.of(moved("DET", "2026-11-27"), left("ATL", "2026-11-03"),
            moved("ATL", "2025-09-01"));

    private final Map<Long, List<String>> linked = new HashMap<>();
    private long nextId = 1;

    @Test
    @DisplayName("그날 기사에서 가장 많이 거론된 팀을 가는 팀으로 두고 지금 소속은 세지 않는다")
    void picksTheMostLinkedTeamOfTheLatestDay() {
        // given 한국 12월 6일 기사 셋(텍사스 둘, 토론토 하나, 지금 소속 다저스는 빼고), 12월 2일 기사(애틀랜타)
        NewsArticle texas = article(MoveKind.TRADE_RUMOR, "2026-12-06T03:00:00Z", "TEX");
        NewsArticle toronto = article(MoveKind.TRADE_RUMOR, "2026-12-06T02:00:00Z", "TOR", "LAD");
        NewsArticle texasAgain = article(MoveKind.TRADE_RUMOR, "2026-12-06T01:00:00Z", "TEX");
        NewsArticle older = article(MoveKind.TRADE_RUMOR, "2026-12-02T01:00:00Z", "ATL");
        WinterMoves.PlayerNews kim = player(2, "김혜성", "LAD", List.of(moved("LAD", "2024-12-18")), texas, toronto, texasAgain, older);

        // when
        WinterMoves moves = WinterMoves.of(List.of(kim), id -> linked.getOrDefault(id, List.of()), NOW);

        // then
        assertThat(moves.players()).containsExactly(new WinterMoves.Latest(2, "김혜성", null, null,
                MoveKind.TRADE_RUMOR, LocalDate.parse("2026-12-06"), "LAD", "TEX", "LA 다저스", "텍사스", null));
    }

    @Test
    @DisplayName("거론된 팀이 없으면 가는 팀을 비운다")
    void leavesTheDestinationEmptyWhenNoTeamIsLinked() {
        // given
        WinterMoves.PlayerNews lee = player(1, "이정후", "SF", List.of(),
                article(MoveKind.TRADE_RUMOR, "2026-12-06T03:00:00Z"));

        // when
        WinterMoves.Latest latest = WinterMoves.of(List.of(lee), id -> linked.getOrDefault(id, List.of()), NOW)
                .players().getFirst();

        // then
        assertThat(latest.team()).isEqualTo("SF");
        assertThat(latest.toTeam()).isNull();
    }

    @Test
    @DisplayName("계약 소식은 계약한 팀을 가는 팀으로, 이동 기록의 계약 전 소속을 떠나는 팀으로 둔다")
    void aSigningLeavesTheTeamBeforeIt() {
        // given 지금 소속은 이미 디트로이트, 이동 기록은 최신순으로 디트로이트 계약 · 애틀랜타 FA 선언
        WinterMoves.PlayerNews ha = player(3, "김하성", "DET", HA_MOVES,
                article(MoveKind.SIGNED, "2026-11-27T03:00:00Z", "DET"),
                article(MoveKind.FA_RUMOR, "2026-11-27T01:00:00Z", "PHI"));

        // when
        WinterMoves.Latest latest = WinterMoves.of(List.of(ha), id -> linked.getOrDefault(id, List.of()), NOW)
                .players().getFirst();

        // then 같은 날 소문 기사가 있어도 계약이 소식이다
        assertThat(latest.kind()).isEqualTo(MoveKind.SIGNED);
        assertThat(latest.team()).isEqualTo("ATL");
        assertThat(latest.toTeam()).isEqualTo("DET");
    }

    @Test
    @DisplayName("계약 날은 처음 보도된 날이고, 그 뒤 평가 기사가 이어져도 밀리지 않는다")
    void aSigningKeepsTheDayItWasFirstReported() {
        // given 11-25 합의 보도, 12-05 평가 기사(둘 다 계약), 11-20 소문(계약 전)
        WinterMoves.PlayerNews ha = player(3, "김하성", "DET", HA_MOVES,
                article(MoveKind.SIGNED, "2026-12-05T03:00:00Z", "DET"),
                article(MoveKind.SIGNED, "2026-11-25T03:00:00Z", "DET"),
                article(MoveKind.FA_RUMOR, "2026-11-24T03:00:00Z", "PHI"));

        // when
        WinterMoves.Latest latest = WinterMoves.of(List.of(ha), id -> linked.getOrDefault(id, List.of()), NOW)
                .players().getFirst();

        // then
        assertThat(latest.kind()).isEqualTo(MoveKind.SIGNED);
        assertThat(latest.date()).isEqualTo(LocalDate.parse("2026-11-25"));
    }

    @Test
    @DisplayName("계약 뒤에 나온 트레이드설은 계약보다 앞선 소식이다")
    void aRumorAfterTheSigningIsTheLatestNews() {
        // given
        WinterMoves.PlayerNews ha = player(3, "김하성", "DET", HA_MOVES,
                article(MoveKind.TRADE_RUMOR, "2026-12-04T03:00:00Z", "SEA", "DET"),
                article(MoveKind.SIGNED, "2026-11-25T03:00:00Z", "DET"));

        // when
        WinterMoves.Latest latest = WinterMoves.of(List.of(ha), id -> linked.getOrDefault(id, List.of()), NOW)
                .players().getFirst();

        // then
        assertThat(latest).extracting(WinterMoves.Latest::kind, WinterMoves.Latest::team, WinterMoves.Latest::toTeam)
                .containsExactly(MoveKind.TRADE_RUMOR, "DET", "SEA");
    }

    @Test
    @DisplayName("방출설도 소문이라 그날 가장 많이 거론된 팀을 가는 팀으로 두고 더 최근이면 트레이드설보다 앞선다")
    void aReleaseRumorIsARumor() {
        // given 12월 6일 방출설(거론 팀 없음 하나, 텍사스 하나), 12월 3일 트레이드설(토론토)
        WinterMoves.PlayerNews kim = player(2, "김혜성", "LAD", List.of(moved("LAD", "2024-12-18")),
                article(MoveKind.RELEASE_RUMOR, "2026-12-06T03:00:00Z"),
                article(MoveKind.RELEASE_RUMOR, "2026-12-06T02:00:00Z", "TEX"),
                article(MoveKind.TRADE_RUMOR, "2026-12-03T02:00:00Z", "TOR"));

        // when
        WinterMoves.Latest latest = WinterMoves.of(List.of(kim), id -> linked.getOrDefault(id, List.of()), NOW)
                .players().getFirst();

        // then
        assertThat(latest).extracting(WinterMoves.Latest::kind, WinterMoves.Latest::date, WinterMoves.Latest::team,
                        WinterMoves.Latest::toTeam)
                .containsExactly(MoveKind.RELEASE_RUMOR, LocalDate.parse("2026-12-06"), "LAD", "TEX");
    }

    @Test
    @DisplayName("계약 뒤에 나온 방출설도 다른 팀이 거론되면 계약보다 앞선 소식이다")
    void aReleaseRumorAfterTheSigningIsTheLatestNews() {
        // given
        WinterMoves.PlayerNews ha = player(3, "김하성", "DET", HA_MOVES,
                article(MoveKind.RELEASE_RUMOR, "2026-12-04T03:00:00Z", "SEA"),
                article(MoveKind.SIGNED, "2026-11-25T03:00:00Z", "DET"));

        // when
        WinterMoves.Latest latest = WinterMoves.of(List.of(ha), id -> linked.getOrDefault(id, List.of()), NOW)
                .players().getFirst();

        // then
        assertThat(latest).extracting(WinterMoves.Latest::kind, WinterMoves.Latest::toTeam)
                .containsExactly(MoveKind.RELEASE_RUMOR, "SEA");
    }

    @Test
    @DisplayName("계약 직후 '안 풀리면 결별' 방출설은 다른 팀이 거론되지 않으면 계약을 가리지 않는다")
    void aReleaseRumorWithoutAnotherTeamDoesNotHideTheSigning() {
        // given 11월 25일 디트로이트 계약, 11월 26일 '예상대로 안 풀리면 시즌 도중 결별' 평가가 방출설로 나뉨(거론 팀 없음)
        WinterMoves.PlayerNews ha = player(3, "김하성", "DET", HA_MOVES,
                article(MoveKind.RELEASE_RUMOR, "2026-11-26T03:00:00Z"),
                article(MoveKind.SIGNED, "2026-11-25T03:00:00Z", "DET"));

        // when
        WinterMoves.Latest latest = WinterMoves.of(List.of(ha), id -> linked.getOrDefault(id, List.of()), NOW)
                .players().getFirst();

        // then
        assertThat(latest).extracting(WinterMoves.Latest::kind, WinterMoves.Latest::date)
                .containsExactly(MoveKind.SIGNED, LocalDate.parse("2026-11-25"));
    }

    @Test
    @DisplayName("FA 선수의 방출설은 방출될 구단이 없어 카드와 창에 이적설로 나온다")
    void aFreeAgentsReleaseRumorIsAnFaRumor() {
        // given FA 김하성, 12월 6일 '애틀랜타가 내보낼 것' 기사가 방출설로 나뉨(필라델피아 거론)
        WinterMoves.PlayerNews ha = freeAgent(3, "김하성", "ATL", List.of(left("ATL", "2026-11-03")),
                article(MoveKind.RELEASE_RUMOR, "2026-12-06T03:00:00Z", "PHI"));

        // when
        WinterMoves moves = WinterMoves.of(List.of(ha), id -> linked.getOrDefault(id, List.of()), NOW);

        // then
        assertThat(moves.players()).extracting(WinterMoves.Latest::kind, WinterMoves.Latest::toTeam)
                .containsExactly(tuple(MoveKind.FA_RUMOR, "PHI"));
        assertThat(moves.stories()).extracting(WinterMoves.Story::kind).containsExactly(MoveKind.FA_RUMOR);
    }

    @Test
    @DisplayName("계약 뒤 소문이라도 계약한 팀 말고 갈 팀이 거론되지 않으면 계약이 소식이다")
    void aRumorWithoutAnotherTeamDoesNotHideTheSigning() {
        // given 11월 25일 디트로이트 계약, 11월 26일 '안 풀리면 시즌 중 결별할 수도' 평가가 트레이드설로 나뉨(거론 팀은
        // 디트로이트뿐이거나 없음)
        WinterMoves.PlayerNews ha = player(3, "김하성", "DET", HA_MOVES,
                article(MoveKind.TRADE_RUMOR, "2026-11-26T05:00:00Z", "DET"),
                article(MoveKind.TRADE_RUMOR, "2026-11-26T03:00:00Z"),
                article(MoveKind.SIGNED, "2026-11-25T03:00:00Z", "DET"));

        // when
        WinterMoves.Latest latest = WinterMoves.of(List.of(ha), id -> linked.getOrDefault(id, List.of()), NOW)
                .players().getFirst();

        // then
        assertThat(latest).extracting(WinterMoves.Latest::kind, WinterMoves.Latest::date, WinterMoves.Latest::toTeam)
                .containsExactly(MoveKind.SIGNED, LocalDate.parse("2026-11-25"), "DET");
    }

    @Test
    @DisplayName("14일보다 오래된 소식이나 팀 영입뿐인 선수는 카드에서 빠지고 창에는 남는다")
    void oldNewsAndTeamAdditionsStayOnlyInTheSheet() {
        // given
        WinterMoves.PlayerNews song = player(4, "송성문", "SD", List.of(),
                article(MoveKind.TEAM_ADDITION, "2026-12-02T03:00:00Z"));
        WinterMoves.PlayerNews bae = player(6, "배지환", null, List.of(),
                article(MoveKind.FA_RUMOR, "2026-11-20T03:00:00Z", "PIT"));

        // when
        WinterMoves moves = WinterMoves.of(List.of(song, bae), id -> linked.getOrDefault(id, List.of()), NOW);

        // then
        assertThat(moves.players()).isEmpty();
        assertThat(moves.stories()).extracting(WinterMoves.Story::nameKo, WinterMoves.Story::kind, WinterMoves.Story::toTeam)
                .containsExactly(tuple("송성문", MoveKind.TEAM_ADDITION, null),
                        tuple("배지환", MoveKind.FA_RUMOR, "PIT"));
    }

    @Test
    @DisplayName("카드 문장은 그날 가장 늦은 기사의 요약에서 그 선수 이름이 처음 나오는 문장이다")
    void theSentenceNamesThePlayer() {
        // given 12월 6일 기사 둘(늦은 것은 여러 선수를 묶어 첫 문장에 이름이 없음), 12월 5일 기사
        WinterMoves.PlayerNews kim = player(2, "김혜성", "LAD", List.of(),
                summarized(article(MoveKind.TRADE_RUMOR, "2026-12-06T03:00:00Z"),
                        "한국인 빅리거 4인방이 반전을 준비하고 있다.\n김혜성은 로스터에서 밀려났다.\n김혜성은 트레이드될 수 있다."),
                summarized(article(MoveKind.TRADE_RUMOR, "2026-12-06T01:00:00Z"), "김혜성이 트레이드 후보로 꼽혔다."),
                summarized(article(MoveKind.TRADE_RUMOR, "2026-12-05T01:00:00Z"), "김혜성이 어제 거론됐다."));

        // when
        WinterMoves.Latest latest = WinterMoves.of(List.of(kim), id -> linked.getOrDefault(id, List.of()), NOW)
                .players().getFirst();

        // then
        assertThat(latest.sentence()).isEqualTo("김혜성은 로스터에서 밀려났다.");
    }

    @Test
    @DisplayName("카드 문장은 카드에 보이는 가는 팀이 거론된 기사에서 고른다")
    void theSentenceIsAboutTheShownTeam() {
        // given 텍사스가 둘, 토론토가 하나(가장 늦음)라 카드의 가는 팀은 텍사스
        WinterMoves.PlayerNews kim = player(2, "김혜성", "LAD", List.of(),
                summarized(article(MoveKind.TRADE_RUMOR, "2026-12-06T03:00:00Z", "TOR"), "토론토가 김혜성을 원한다."),
                summarized(article(MoveKind.TRADE_RUMOR, "2026-12-06T02:00:00Z", "TEX"), "김혜성의 트레이드 가능성이 커졌다고 미국 매체가 보도했다."),
                article(MoveKind.TRADE_RUMOR, "2026-12-06T01:00:00Z", "TEX"));

        // when
        WinterMoves.Latest latest = WinterMoves.of(List.of(kim), id -> linked.getOrDefault(id, List.of()), NOW)
                .players().getFirst();

        // then
        assertThat(latest.toTeam()).isEqualTo("TEX");
        assertThat(latest.sentence()).isEqualTo("김혜성의 트레이드 가능성이 커졌다고 미국 매체가 보도했다.");
    }

    @Test
    @DisplayName("한 기사가 여러 팀을 거론하면 카드에 보이는 팀 이름이 함께 나오는 문장을 고른다")
    void theSentenceMentionsTheShownTeamWhenAnArticleLinksSeveral() {
        // given 늦은 기사는 토론토와 텍사스를 함께 거론, 앞선 기사는 텍사스만이라 카드의 가는 팀은 텍사스
        WinterMoves.PlayerNews kim = player(2, "김혜성", "LAD", List.of(),
                summarized(article(MoveKind.TRADE_RUMOR, "2026-12-06T03:00:00Z", "TOR", "TEX"),
                        "토론토가 김혜성에게 관심을 보인다.\n텍사스도 김혜성의 행선지로 꼽혔다."),
                article(MoveKind.TRADE_RUMOR, "2026-12-06T02:00:00Z", "TEX"));

        // when
        WinterMoves.Latest latest = WinterMoves.of(List.of(kim), id -> linked.getOrDefault(id, List.of()), NOW)
                .players().getFirst();

        // then
        assertThat(latest.toTeam()).isEqualTo("TEX");
        assertThat(latest.sentence()).isEqualTo("텍사스도 김혜성의 행선지로 꼽혔다.");
    }

    @Test
    @DisplayName("요약에 선수 이름이 없으면 첫 문장을, 그날 기사에 요약이 없으면 문장을 비운다")
    void theSentenceFallsBackToTheFirstOneOrNothing() {
        // given 이정후: 이름 없는 요약. 김혜성: 그날 기사는 요약이 없고 전날 기사에만 있음
        WinterMoves.PlayerNews lee = player(1, "이정후", "SF", List.of(),
                summarized(article(MoveKind.TRADE_RUMOR, "2026-12-06T03:00:00Z"), "샌프란시스코가 외야를 정리한다.\n선발이 필요하다."));
        WinterMoves.PlayerNews kim = player(2, "김혜성", "LAD", List.of(),
                article(MoveKind.TRADE_RUMOR, "2026-12-05T03:00:00Z"),
                summarized(article(MoveKind.TRADE_RUMOR, "2026-12-04T03:00:00Z"), "김혜성이 거론됐다."));

        // when
        WinterMoves moves = WinterMoves.of(List.of(lee, kim), id -> linked.getOrDefault(id, List.of()), NOW);

        // then
        assertThat(moves.players()).extracting(WinterMoves.Latest::nameKo, WinterMoves.Latest::sentence)
                .containsExactly(tuple("이정후", "샌프란시스코가 외야를 정리한다."), tuple("김혜성", null));
    }

    @Test
    @DisplayName("계약 문장은 뒤에 이어진 평가 기사가 아니라 처음 보도한 날 기사에서 고른다")
    void theSigningSentenceComesFromTheFirstReport() {
        // given
        WinterMoves.PlayerNews ha = player(3, "김하성", "DET", HA_MOVES,
                summarized(article(MoveKind.SIGNED, "2026-12-05T03:00:00Z", "DET"), "디트로이트의 김하성 계약은 혹평을 받았다."),
                summarized(article(MoveKind.SIGNED, "2026-11-25T03:00:00Z", "DET"), "김하성이 디트로이트와 1년 계약했다."));

        // when
        WinterMoves.Latest latest = WinterMoves.of(List.of(ha), id -> linked.getOrDefault(id, List.of()), NOW)
                .players().getFirst();

        // then
        assertThat(latest.sentence()).isEqualTo("김하성이 디트로이트와 1년 계약했다.");
    }

    @Test
    @DisplayName("카드는 소식이 늦은 선수부터 둔다")
    void ordersPlayersByTheirLatestNews() {
        // given
        WinterMoves.PlayerNews ha = player(3, "김하성", "DET", HA_MOVES,
                article(MoveKind.SIGNED, "2026-11-27T03:00:00Z", "DET"));
        WinterMoves.PlayerNews lee = player(1, "이정후", "SF", List.of(),
                article(MoveKind.TRADE_RUMOR, "2026-12-06T03:00:00Z"));

        // when
        WinterMoves moves = WinterMoves.of(List.of(ha, lee), id -> linked.getOrDefault(id, List.of()), NOW);

        // then
        assertThat(moves.players()).extracting(WinterMoves.Latest::nameKo).containsExactly("이정후", "김하성");
    }

    @Test
    @DisplayName("계약 중인 선수의 '계약' 기사는 그 팀으로 옮긴 이동 기록이 없으면 카드와 창에서 빠지고 앞선 소문이 소식이다")
    void aSigningWithoutAMoveIsNotTrustedForAContractedPlayer() {
        // given 이정후(샌프란시스코와 계약 중, 3년 전 입단): 12월 6일 지난 계약 평가 기사(SF), 12월 5일 다른 선수의
        // 계약 기사(SEA)가 '계약'으로 나뉨, 12월 4일 트레이드설
        WinterMoves.PlayerNews lee = player(1, "이정후", "SF", List.of(moved("SF", "2023-12-15")),
                article(MoveKind.SIGNED, "2026-12-06T03:00:00Z", "SF"),
                article(MoveKind.SIGNED, "2026-12-05T03:00:00Z", "SEA"),
                article(MoveKind.TRADE_RUMOR, "2026-12-04T03:00:00Z", "SD"));

        // when
        WinterMoves moves = WinterMoves.of(List.of(lee), id -> linked.getOrDefault(id, List.of()), NOW);

        // then
        assertThat(moves.players()).extracting(WinterMoves.Latest::kind, WinterMoves.Latest::toTeam)
                .containsExactly(tuple(MoveKind.TRADE_RUMOR, "SD"));
        assertThat(moves.stories()).extracting(WinterMoves.Story::kind).containsExactly(MoveKind.TRADE_RUMOR);
    }

    @Test
    @DisplayName("떠난 기록만 있는 팀이 거론된 '계약' 기사는 믿지 않는다")
    void aSigningWithTheTeamHeLeftIsNotTrusted() {
        // given 디트로이트와 계약한 김하성(FA 아님): 12월 4일 애틀랜타 사정 기사가 '계약 ATL'로 잘못 나뉨,
        // 애틀랜타는 11월 3일 FA 선언으로 떠난 기록만 있다
        WinterMoves.PlayerNews ha = player(3, "김하성", "DET", HA_MOVES,
                article(MoveKind.SIGNED, "2026-12-04T03:00:00Z", "ATL"),
                article(MoveKind.SIGNED, "2026-11-25T03:00:00Z", "DET"));

        // when
        WinterMoves moves = WinterMoves.of(List.of(ha), id -> linked.getOrDefault(id, List.of()), NOW);

        // then
        assertThat(moves.players()).extracting(WinterMoves.Latest::toTeam, WinterMoves.Latest::date)
                .containsExactly(tuple("DET", LocalDate.parse("2026-11-25")));
        assertThat(moves.stories()).extracting(WinterMoves.Story::toTeam).containsExactly("DET");
    }

    @Test
    @DisplayName("부상자 명단 복귀·FA 선언 기록은 그 팀으로 옮겨 간 기록이 아니라 계약 기사를 믿게 하지 않는다")
    void statusChangesDoNotTrustASigning() {
        // given 이정후(샌프란시스코와 계약 중): 9월 29일 부상자 명단 복귀(SC) 기록, 12월 1일 동료의 SF 계약 기사가 '계약 SF'로
        // 나뉨, 12월 5일 갈 팀 없는 트레이드설. 김하성: 10월 29일 애틀랜타에서 FA 선언(DFA), 11월 27일 디트로이트 FA 계약(SFA)
        WinterMoves.PlayerNews lee = player(1, "이정후", "SF", List.of(WinterMoves.Moved.of("SF", LocalDate.parse("2026-09-29"), "SC")),
                article(MoveKind.TRADE_RUMOR, "2026-12-05T03:00:00Z"),
                article(MoveKind.SIGNED, "2026-12-01T03:00:00Z", "SF"));
        List<WinterMoves.Moved> haMoves = List.of(WinterMoves.Moved.of("DET", LocalDate.parse("2026-11-27"), "SFA"),
                WinterMoves.Moved.of("ATL", LocalDate.parse("2026-10-29"), "DFA"));

        // when
        WinterMoves moves = WinterMoves.of(List.of(lee), id -> linked.getOrDefault(id, List.of()), NOW);

        // then
        assertThat(moves.players()).extracting(WinterMoves.Latest::kind, WinterMoves.Latest::date)
                .containsExactly(tuple(MoveKind.TRADE_RUMOR, LocalDate.parse("2026-12-05")));
        assertThat(haMoves).extracting(WinterMoves.Moved::arrived).containsExactly(true, false);
    }

    @Test
    @DisplayName("FA 선수의 계약 기사는 이동 기록이 생기기 전에도 카드에 오르고 떠나는 팀은 마지막 소속이다")
    void aFreeAgentSigningShowsBeforeTheMoveIsRecorded() {
        // given 김하성 FA(마지막 소속 애틀랜타), 11월 25일 디트로이트 합의 보도, 이동 기록은 아직 애틀랜타 FA 선언뿐
        WinterMoves.PlayerNews ha = freeAgent(3, "김하성", "ATL", List.of(left("ATL", "2026-11-03")),
                article(MoveKind.SIGNED, "2026-11-25T03:00:00Z", "DET"));

        // when
        WinterMoves.Latest latest = WinterMoves.of(List.of(ha), id -> linked.getOrDefault(id, List.of()), NOW)
                .players().getFirst();

        // then
        assertThat(latest).extracting(WinterMoves.Latest::kind, WinterMoves.Latest::team, WinterMoves.Latest::toTeam)
                .containsExactly(MoveKind.SIGNED, "ATL", "DET");
    }

    @Test
    @DisplayName("FA로 나갔다가 같은 팀과 다시 계약해도 떠나는 팀을 비운다")
    void reSigningAfterFreeAgencyLeavesNoTeamBehind() {
        // given 이번 겨울 디트로이트에서 FA, 다시 디트로이트와 계약, 그 전 시즌 애틀랜타
        WinterMoves.PlayerNews ha = player(3, "김하성", "DET",
                List.of(moved("DET", "2026-11-30"), moved("DET", "2026-11-03"), moved("ATL", "2025-11-27")),
                article(MoveKind.SIGNED, "2026-11-30T03:00:00Z", "DET"));

        // when
        WinterMoves.Latest latest = WinterMoves.of(List.of(ha), id -> linked.getOrDefault(id, List.of()), NOW)
                .players().getFirst();

        // then
        assertThat(latest.team()).isNull();
    }

    @Test
    @DisplayName("계약한 팀이 거론되지 않은 '계약' 기사는 앞선 트레이드설을 가리지 않는다")
    void aSigningWithoutTeamDoesNotHideEarlierRumors() {
        // given 12월 6일 계약 평가 기사(거론 팀 없음), 12월 4일 트레이드설
        WinterMoves.PlayerNews lee = player(1, "이정후", "SF", List.of(),
                article(MoveKind.SIGNED, "2026-12-06T03:00:00Z"),
                article(MoveKind.TRADE_RUMOR, "2026-12-04T03:00:00Z", "SEA"));

        // when
        WinterMoves.Latest latest = WinterMoves.of(List.of(lee), id -> linked.getOrDefault(id, List.of()), NOW)
                .players().getFirst();

        // then
        assertThat(latest).extracting(WinterMoves.Latest::kind, WinterMoves.Latest::date, WinterMoves.Latest::toTeam)
                .containsExactly(MoveKind.TRADE_RUMOR, LocalDate.parse("2026-12-04"), "SEA");
    }

    @ParameterizedTest(name = "{0} 소식이면 카드에 {1}")
    @CsvSource({"2026-11-23T03:00:00Z, true", "2026-11-22T03:00:00Z, false"})
    @DisplayName("카드에는 한국 날짜로 14일 전 소식까지 오르고 15일 전 소식은 오르지 않는다")
    void theCardKeepsTwoWeeksOfNews(String publishedAt, boolean shown) {
        // given 지금은 한국 12월 7일 오전
        WinterMoves.PlayerNews lee = player(1, "이정후", "SF", List.of(),
                article(MoveKind.TRADE_RUMOR, publishedAt, "SEA"));

        // when
        WinterMoves moves = WinterMoves.of(List.of(lee), id -> linked.getOrDefault(id, List.of()), NOW);

        // then
        assertThat(moves.players()).hasSize(shown ? 1 : 0);
    }

    private static NewsArticle summarized(NewsArticle article, String summary) {
        ReflectionTestUtils.setField(article, "summary", summary);
        return article;
    }

    private WinterMoves.PlayerNews player(long id, String name, String team, List<WinterMoves.Moved> moves, NewsArticle... news) {
        for (NewsArticle a : news) {
            ReflectionTestUtils.setField(a, "subject", name);
        }
        return new WinterMoves.PlayerNews(id, name, null, null, team, false, moves, List.of(news));
    }

    private WinterMoves.PlayerNews freeAgent(long id, String name, String team, List<WinterMoves.Moved> moves, NewsArticle... news) {
        WinterMoves.PlayerNews p = player(id, name, team, moves, news);
        return new WinterMoves.PlayerNews(p.playerId(), p.nameKo(), null, null, team, true, moves, p.news());
    }

    private static WinterMoves.Moved moved(String team, String date) {
        return new WinterMoves.Moved(team, LocalDate.parse(date), true);
    }

    /** 떠난 팀만 있는 이동 기록(FA 선언, 방출) */
    private static WinterMoves.Moved left(String team, String date) {
        return new WinterMoves.Moved(team, LocalDate.parse(date), false);
    }

    private NewsArticle article(MoveKind kind, String publishedAt, String... linkedTeams) {
        long id = nextId++;
        Instant at = Instant.parse(publishedAt);
        NewsArticle a = new NewsArticle("선수", "https://news.example.kr/" + id, "h" + id, "기사 " + id, "스포츠신문", at, at);
        ReflectionTestUtils.setField(a, "id", id);
        a.destinationsTagged("fake/m2", at, false, kind);
        linked.put(id, List.of(linkedTeams));
        return a;
    }
}
