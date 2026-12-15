package com.korleaguer.client;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDate;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.LongStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.allOf;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withException;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

/**
 * 네트워크 없이 HttpMlbClient를 확인한다. 응답은 statsapi.mlb.com에서 받아 둔 실제 응답(src/test/resources/mlb, 2026-11-10)이다.
 * - people-batch.json: /api/v1/people?personIds=(명단 6명)&hydrate=currentTeam
 * - transactions-808970.json: /api/v1/transactions?playerId=808970&startDate=2025-01-01&endDate=2026-12-31
 * - team-1960.json: /api/v1/teams/1960
 * - gamelog-hitting-808975.json: /api/v1/people/808975/stats?stats=gameLog&group=hitting&season=2026 (앞 3경기만 남김)
 * - gamelog-pitching-808970.json: /api/v1/people/808970/stats?stats=gameLog&group=pitching&season=2026
 * - schedule-137-119-2026.json: /api/v1/schedule?sportId=1&teamId=137,119&season=2026 (경기 몇 개만 남김)
 * - schedule-119-2027-03-25-tbd.json: /api/v1/schedule?sportId=1&teamId=119&startDate=2027-03-25&endDate=2027-03-25
 *   (2026-12-16, 시작 시각이 정해지지 않은 개막 경기 하나)
 * - boxscore-823165.json: /api/v1/game/823165/boxscore (선수 몇 명과 쓰는 칸만 남김)
 * - season-2027.json: /api/v1/seasons/2027?sportId=1 (날짜 칸 몇 개만 남김)
 * - league-sabermetrics-hitting-2026.json: /api/v1/stats?stats=sabermetrics&group=hitting&season=2026&sportIds=1
 *   &playerPool=ALL&limit=2000 (2026-11-13, 751명 중 2명만 남김: 트레이드된 Luis Arraez, 이정후)
 * - league-season-pitching-2026.json: 같은 주소의 stats=season&group=pitching (2026-11-13, 868명 중 2명만 남김:
 *   트레이드된 Tarik Skubal, 고우석)
 * - yearbyyear-hitting-673490.json: /api/v1/people/673490/stats?stats=yearByYear&group=hitting&sportId=1
 *   (김하성, 2025는 팀별 두 줄과 합친 줄)
 * - schedule-gamepks-minors.json: /api/v1/schedule?gamePks=815254,816374&hydrate=team (2026-11-13, 마이너 경기 둘:
 *   김혜성 오클라호마시티 홈 경기, 고우석 톨레도 원정 경기. 팀은 쓰는 칸만 남김)
 */
class HttpMlbClientTest {

    private static final long SECOND = Duration.ofSeconds(1).toNanos();

    // 가짜 시계: 잠든 만큼만 시간이 흐른다.
    private final long[] now = {0};
    private MockRestServiceServer server;
    private HttpMlbClient client;

    @BeforeEach
    void setUp() {
        RestClient.Builder builder = RestClient.builder().baseUrl("http://mlb.test");
        server = MockRestServiceServer.bindTo(builder).build();
        RateLimiter limiter = new RateLimiter(1, Duration.ofSeconds(1), () -> now[0], nanos -> now[0] += nanos);
        client = new HttpMlbClient(builder.build(), limiter);
    }

    @Test
    @DisplayName("여러 선수를 한 번에 요청해 신상과 소속 팀을 읽는다")
    void readsPeopleInOneRequest() {
        // given
        server.expect(requestTo(allOf(containsString("/api/v1/people?"),
                        containsString("personIds=673490,678225,808970"), containsString("hydrate=currentTeam"))))
                .andRespond(withSuccess(fixture("people-batch.json"), MediaType.APPLICATION_JSON));

        // when
        List<MlbPerson> people = client.getPeople(List.of(808970L, 673490L, 678225L));

        // then
        assertThat(people).hasSize(6);
        MlbPerson go = people.stream().filter(p -> p.id() == 808970L).findFirst().orElseThrow();
        assertThat(go.fullName()).isEqualTo("Woo-Suk Go");
        assertThat(go.birthDate()).isEqualTo("1998-08-06");
        assertThat(go.height()).isEqualTo("5' 11\"");
        assertThat(go.weight()).isEqualTo(198);
        assertThat(go.primaryPosition().abbreviation()).isEqualTo("P");
        assertThat(go.pitchHand().description()).isEqualTo("Right");
        assertThat(go.mlbDebutDate()).isEqualTo("2026-07-09");
        assertThat(go.currentTeam().id()).isEqualTo(1960L);
        assertThat(go.currentTeam().name()).isEqualTo("St. Paul Saints");
        assertThat(go.currentTeam().parentOrgId()).isEqualTo(142L);
        // currentTeam에는 리그 단계(sport)가 없다. 그래서 마이너 팀은 팀 조회가 따로 필요하다.
        assertThat(go.currentTeam().sportId()).isNull();
        MlbPerson lee = people.stream().filter(p -> p.id() == 808982L).findFirst().orElseThrow();
        assertThat(lee.primaryPosition().abbreviation()).isEqualTo("RF");
        assertThat(lee.batSide().description()).isEqualTo("Left");
        assertThat(lee.birthCity()).isEqualTo("Seoul");
        assertThat(lee.birthCountry()).isEqualTo("Republic of Korea");
        server.verify();
    }

    @Test
    @DisplayName("타자의 경기별 기록에서 경기·팀·상대·타수를 읽는다")
    void readsHittingGameLog() {
        // given
        server.expect(requestTo(allOf(containsString("/api/v1/people/808975/stats"), containsString("stats=gameLog"),
                        containsString("group=hitting"), containsString("season=2026"))))
                .andRespond(withSuccess(fixture("gamelog-hitting-808975.json"), MediaType.APPLICATION_JSON));

        // when
        List<MlbGameLogSplit> splits = client.getGameLog(808975, MlbClient.Group.HITTING, 2026);

        // then
        assertThat(splits).hasSize(3);
        MlbGameLogSplit first = splits.getFirst();
        assertThat(first.gamePk()).isEqualTo(822756L);
        assertThat(first.date()).isEqualTo("2026-04-05");
        assertThat(first.gameType()).isEqualTo("R");
        assertThat(first.isHome()).isFalse();
        assertThat(first.team().id()).isEqualTo(119L);
        assertThat(first.opponent().id()).isEqualTo(120L);
        assertThat(first.player().id()).isEqualTo(808975L);
        assertThat(first.stat().gamesPlayed()).isEqualTo(1);
        assertThat(first.stat().atBats()).isZero();
    }

    @Test
    @DisplayName("투수의 경기별 기록에서 이닝·자책점·탈삼진·투구 수를 읽는다")
    void readsPitchingGameLog() {
        // given
        server.expect(requestTo(allOf(containsString("/api/v1/people/808970/stats"), containsString("group=pitching"))))
                .andRespond(withSuccess(fixture("gamelog-pitching-808970.json"), MediaType.APPLICATION_JSON));

        // when
        List<MlbGameLogSplit> splits = client.getGameLog(808970, MlbClient.Group.PITCHING, 2026);

        // then
        assertThat(splits).hasSize(4);
        MlbStat debut = splits.getFirst().stat();
        assertThat(splits.getFirst().gamePk()).isEqualTo(823683L);
        assertThat(debut.outs()).isEqualTo(3);
        assertThat(debut.inningsPitched()).isEqualTo("1.0");
        assertThat(debut.earnedRuns()).isEqualTo(1);
        assertThat(debut.homeRuns()).isEqualTo(1);
        assertThat(debut.strikeOuts()).isEqualTo(1);
        assertThat(debut.numberOfPitches()).isEqualTo(18);
        assertThat(debut.gamesStarted()).isZero();
    }

    @Test
    @DisplayName("마이너 경기의 타격과 투구를 한 번에 요청해 리그 단계(AAA·AA)까지 읽는다")
    void readsMinorGameLogForHittingAndPitchingAtOnce() {
        // given
        // 실제 응답(2026 고우석, 경기 몇 개만 남겨 저장): 투구 3경기(트리플A 2·더블A 1), 타격 1경기.
        // 경기마다 단계(sport)와 홀드가 온다.
        server.expect(requestTo(allOf(containsString("/api/v1/people/808970/stats"), containsString("stats=gameLog"),
                        containsString("group=hitting,pitching"), containsString("leagueListId=milb_all"),
                        containsString("season=2026"))))
                .andRespond(withSuccess(fixture("gamelog-minors-808970.json"), MediaType.APPLICATION_JSON));

        // when
        MlbMinorGameLog log = client.getMinorGameLog(808970, 2026);

        // then
        assertThat(log.pitching()).hasSize(3);
        assertThat(log.hitting()).hasSize(1);
        assertThat(log.counts()).isEqualTo(new MlbMinorGames(1, 3));
        MlbGameLogSplit first = log.pitching().getFirst();
        assertThat(first.date()).isEqualTo("2026-03-29");
        assertThat(first.sportId()).isEqualTo(11L);
        assertThat(first.sport().abbreviation()).isEqualTo("AAA");
        assertThat(first.team().name()).isEqualTo("Toledo Mud Hens");
        assertThat(first.stat().holds()).isEqualTo(1);
        assertThat(first.stat().outs()).isEqualTo(1);
        assertThat(log.pitching().get(1).sport().abbreviation()).isEqualTo("AA");
    }

    @Test
    @DisplayName("마이너 경기가 없으면 빈 기록으로 읽는다")
    void minorGameLogIsEmptyWhenNoMinorGames() {
        // given
        server.expect(requestTo(containsString("/api/v1/people/808982/stats")))
                .andRespond(withSuccess("{\"stats\":[]}", MediaType.APPLICATION_JSON));

        // when // then
        assertThat(client.getMinorGameLog(808982, 2026)).isEqualTo(MlbMinorGameLog.NONE);
    }

    @Test
    @DisplayName("경기 번호로 마이너 경기를 요청해 팀 연고지와 점수를 읽는다")
    void readsMinorGamesByGamePkWithTeamPlaces() {
        // given
        server.expect(requestTo(allOf(containsString("/api/v1/schedule?"), containsString("gamePks=815254,816374"),
                        containsString("hydrate=team"))))
                .andRespond(withSuccess(fixture("schedule-gamepks-minors.json"), MediaType.APPLICATION_JSON));

        // when
        List<MlbScheduleGame> games = client.getGames(List.of(816374L, 815254L));

        // then
        assertThat(games).extracting(MlbScheduleGame::gamePk).containsExactly(815254L, 816374L);
        MlbScheduleGame okc = games.getFirst();
        assertThat(okc.gameDate()).isEqualTo("2026-03-28T00:05:00Z");
        assertThat(okc.status().abstractGameState()).isEqualTo("Final");
        assertThat(okc.teams().home().team().id()).isEqualTo(238L);
        assertThat(okc.teams().home().team().franchiseName()).isEqualTo("Oklahoma City");
        assertThat(okc.teams().home().score()).isEqualTo(1);
        assertThat(okc.teams().away().team().franchiseName()).isEqualTo("Albuquerque");
        assertThat(okc.teams().away().score()).isEqualTo(3);
    }

    @Test
    @DisplayName("경기 41개를 물으면 40개씩 나눠 두 번 요청한다")
    void manyGamesAreAskedFortyAtATime() {
        // given
        String firstForty = LongStream.rangeClosed(1, 40).mapToObj(String::valueOf).collect(Collectors.joining(","));
        server.expect(requestTo(containsString("gamePks=" + firstForty + "&")))
                .andRespond(withSuccess("{\"dates\":[]}", MediaType.APPLICATION_JSON));
        server.expect(requestTo(containsString("gamePks=41&")))
                .andRespond(withSuccess("{\"dates\":[]}", MediaType.APPLICATION_JSON));

        // when // then
        assertThat(client.getGames(LongStream.rangeClosed(1, 41).boxed().toList())).isEmpty();

        server.verify();
        assertThat(client.requestCount()).isEqualTo(2);
    }

    @Test
    @DisplayName("여러 팀의 시즌 일정을 한 번에 요청하고 연기된 경기는 두 번 나온다")
    void readsSeasonScheduleForSeveralTeams() {
        // given
        server.expect(requestTo(allOf(containsString("/api/v1/schedule"), containsString("sportId=1"),
                        containsString("teamId=119,137"), containsString("season=2026"))))
                .andRespond(withSuccess(fixture("schedule-137-119-2026.json"), MediaType.APPLICATION_JSON));

        // when
        List<MlbScheduleGame> games = client.getSeasonSchedule(List.of(137L, 119L), 2026);

        // then
        assertThat(games).extracting(MlbScheduleGame::gameType).contains("R", "D", "S");
        MlbScheduleGame opener = games.stream().filter(g -> g.gamePk() == 823244L).findFirst().orElseThrow();
        assertThat(opener.gameDate()).isEqualTo("2026-03-26T00:05:00Z");
        assertThat(opener.officialDate()).isEqualTo("2026-03-25");
        assertThat(opener.status().abstractGameState()).isEqualTo("Final");
        assertThat(opener.status().startTimeTBD()).isFalse();
        assertThat(opener.teams().home().team().id()).isEqualTo(137L);
        assertThat(opener.teams().away().score()).isEqualTo(7);
        assertThat(opener.venue().name()).isEqualTo("Oracle Park");
        // 연기된 경기는 같은 gamePk로 두 번 나온다(원래 날짜 + 다시 잡힌 날짜).
        assertThat(games).filteredOn(g -> g.gamePk() == 823471L)
                .extracting(g -> g.status().detailedState())
                .containsExactlyInAnyOrder("Postponed", "Final");
    }

    @Test
    @DisplayName("시작 시각이 정해지지 않은 경기는 시각 미정 표시와 임시 시각을 함께 읽는다")
    void readsStartTimeTbd() {
        // given
        server.expect(requestTo(allOf(containsString("/api/v1/schedule"), containsString("teamId=119"),
                        containsString("startDate=2027-03-25"))))
                .andRespond(withSuccess(fixture("schedule-119-2027-03-25-tbd.json"), MediaType.APPLICATION_JSON));

        // when
        List<MlbScheduleGame> games = client.getSchedule(List.of(119L), LocalDate.of(2027, 3, 25),
                LocalDate.of(2027, 3, 25));

        // then
        MlbScheduleGame opener = games.getFirst();
        assertThat(opener.status().startTimeTBD()).isTrue();
        // 임시 시각(미국 동부 06:33)이다. 저장할 때 어림한 시각으로 바꾼다(GameWriter)
        assertThat(opener.gameDate()).isEqualTo("2027-03-25T10:33:00Z");
        assertThat(opener.officialDate()).isEqualTo("2027-03-25");
    }

    @Test
    @DisplayName("날짜를 정해 일정을 요청하고 경기가 없으면 빈 목록으로 읽는다")
    void readsScheduleByDates() {
        // given
        server.expect(requestTo(allOf(containsString("/api/v1/schedule"), containsString("teamId=137"),
                        containsString("startDate=2026-09-25"), containsString("endDate=2026-09-26"))))
                .andRespond(withSuccess("{\"dates\":[]}", MediaType.APPLICATION_JSON));

        // when // then
        assertThat(client.getSchedule(List.of(137L), LocalDate.of(2026, 9, 25), LocalDate.of(2026, 9, 26))).isEmpty();
    }

    @Test
    @DisplayName("박스스코어에서 점수와 선발·교체·벤치 선수의 기록을 읽는다")
    void readsBoxscore() {
        // given
        server.expect(requestTo("http://mlb.test/api/v1/game/823165/boxscore"))
                .andRespond(withSuccess(fixture("boxscore-823165.json"), MediaType.APPLICATION_JSON));

        // when
        MlbBoxscore box = client.getBoxscore(823165);

        // then
        MlbBoxscore.Side home = box.teams().home();
        assertThat(home.team().id()).isEqualTo(137L);
        assertThat(home.runs()).isEqualTo(3);
        assertThat(box.teams().away().runs()).isEqualTo(4);
        assertThat(home.pitchers()).startsWith(683363L, 701474L);
        // 선발 타자
        MlbBoxscore.Player starter = home.player(813841);
        assertThat(starter.battingOrder()).isEqualTo("100");
        assertThat(starter.gameStatus().isSubstitute()).isFalse();
        assertThat(starter.batting().atBats()).isEqualTo(4);
        assertThat(starter.batting().doubles()).isEqualTo(1);
        assertThat(starter.pitching()).isNull();
        // 교체 타자
        MlbBoxscore.Player sub = home.player(701852);
        assertThat(sub.battingOrder()).isEqualTo("801");
        assertThat(sub.gameStatus().isSubstitute()).isTrue();
        // 투수: 타격 기록은 빈 객체
        MlbBoxscore.Player starterPitcher = home.player(683363);
        assertThat(starterPitcher.batting()).isNull();
        assertThat(starterPitcher.pitching().outs()).isEqualTo(9);
        // 벤치 선수: 둘 다 없음
        assertThat(home.player(681916).gameStatus()).isNotNull();
        assertThat(home.player(681916).batting()).isNull();
        assertThat(home.player(681916).pitching()).isNull();
        assertThat(home.player(999)).isNull();
    }

    @Test
    @DisplayName("이동 기록에서 날짜·종류·두 팀을 읽고 떠난 팀이 없으면 비워 둔다")
    void readsTransactions() {
        // given
        server.expect(requestTo(allOf(containsString("/api/v1/transactions"), containsString("playerId=808970"),
                        containsString("startDate=2025-01-01"), containsString("endDate=2026-12-31"))))
                .andRespond(withSuccess(fixture("transactions-808970.json"), MediaType.APPLICATION_JSON));

        // when
        List<MlbTransaction> moves = client.getTransactions(808970, LocalDate.of(2025, 1, 1),
                LocalDate.of(2026, 12, 31));

        // then
        assertThat(moves).hasSize(35);
        MlbTransaction outright = moves.stream().filter(m -> m.id() == 940170L).findFirst().orElseThrow();
        assertThat(outright.date()).isEqualTo("2026-08-30");
        assertThat(outright.typeCode()).isEqualTo("OUT");
        assertThat(outright.typeDesc()).isEqualTo("Outrighted");
        assertThat(outright.description()).isEqualTo("Minnesota Twins sent RHP Woo-Suk Go outright to St. Paul Saints.");
        assertThat(outright.fromTeam().id()).isEqualTo(142L);
        assertThat(outright.toTeam().name()).isEqualTo("St. Paul Saints");
        assertThat(outright.person().id()).isEqualTo(808970L);
        // toTeam만 있는 줄
        MlbTransaction designated = moves.stream().filter(m -> m.id() == 939845L).findFirst().orElseThrow();
        assertThat(designated.fromTeam()).isNull();
        assertThat(designated.toTeam().id()).isEqualTo(142L);
    }

    @Test
    @DisplayName("팀 정보에서 이름·약자·리그 단계·상위 구단을 읽는다")
    void readsTeamSport() {
        // given
        server.expect(requestTo("http://mlb.test/api/v1/teams/1960"))
                .andRespond(withSuccess(fixture("team-1960.json"), MediaType.APPLICATION_JSON));

        // when
        MlbTeam team = client.getTeam(1960);

        // then
        assertThat(team.name()).isEqualTo("St. Paul Saints");
        assertThat(team.abbreviation()).isEqualTo("STP");
        assertThat(team.sportId()).isEqualTo(11L);
        assertThat(team.parentOrgId()).isEqualTo(142L);
    }

    @Test
    @DisplayName("시즌 정보에서 정규시즌 시작·끝과 포스트시즌 끝 날짜를 읽는다")
    void readsSeasonDates() {
        // given
        server.expect(requestTo("http://mlb.test/api/v1/seasons/2027?sportId=1"))
                .andRespond(withSuccess(fixture("season-2027.json"), MediaType.APPLICATION_JSON));

        // when
        MlbSeason season = client.getSeason(2027);

        // then
        assertThat(season.seasonId()).isEqualTo("2027");
        assertThat(season.regularSeasonStartDate()).isEqualTo("2027-03-25");
        assertThat(season.regularSeasonEndDate()).isEqualTo("2027-09-26");
        assertThat(season.postSeasonEndDate()).isEqualTo("2027-10-31");
    }

    @Test
    @DisplayName("아직 발표되지 않은 시즌을 물으면 시즌 정보가 비어 있다")
    void unannouncedSeasonIsNull() {
        // given
        // 아직 발표되지 않은 해는 200에 빈 목록이 온다(2031로 확인, 2026-11-10).
        server.expect(requestTo("http://mlb.test/api/v1/seasons/2031?sportId=1"))
                .andRespond(withSuccess("{\"copyright\":\"...\",\"seasons\":[]}", MediaType.APPLICATION_JSON));

        // when // then
        assertThat(client.getSeason(2031)).isNull();
    }

    @Test
    @DisplayName("리그 전체 타자의 세부 기록을 한 번에 요청하고 이적 선수도 한 줄로 읽는다")
    void readsLeagueSabermetricsForEveryPlayerAtOnce() {
        // given
        server.expect(requestTo(allOf(containsString("/api/v1/stats?"), containsString("stats=sabermetrics"),
                        containsString("group=hitting"), containsString("season=2026"), containsString("sportIds=1"),
                        containsString("playerPool=ALL"), containsString("limit=2000"))))
                .andRespond(withSuccess(fixture("league-sabermetrics-hitting-2026.json"), MediaType.APPLICATION_JSON));

        // when
        List<MlbSeasonSplit> splits = client.getLeagueSabermetrics(MlbClient.Group.HITTING, 2026);

        // then
        assertThat(splits).hasSize(2);
        MlbSeasonSplit lee = splits.stream().filter(s -> s.player().id() == 808982L).findFirst().orElseThrow();
        assertThat(lee.stat().wRcPlus()).isEqualTo(101.786);
        assertThat(lee.stat().war()).isEqualTo(0.9662);
        assertThat(lee.stat().batting()).isEqualTo(1.24587);
        assertThat(lee.stat().baseRunning()).isEqualTo(0.682732);
        assertThat(lee.stat().fielding()).isEqualTo(-5.63329);
        assertThat(lee.stat().positional()).isEqualTo(-5.63443);
        // 리그 전체 응답은 트레이드된 선수도 한 줄이다(팀 수와 마지막 팀이 같이 온다)
        MlbSeasonSplit traded = splits.stream().filter(s -> s.player().id() == 650333L).findFirst().orElseThrow();
        assertThat(traded.numTeams()).isEqualTo(2);
        assertThat(traded.team()).isNotNull();
        assertThat(traded.combined()).isFalse();
    }

    @Test
    @DisplayName("리그 전체 투수의 시즌 합계에서 이닝·탈삼진·평균자책점을 읽는다")
    void readsLeaguePitchingSeasonTotals() {
        // given
        server.expect(requestTo(allOf(containsString("/api/v1/stats?"), containsString("stats=season"),
                        containsString("group=pitching"), containsString("playerPool=ALL"))))
                .andRespond(withSuccess(fixture("league-season-pitching-2026.json"), MediaType.APPLICATION_JSON));

        // when
        List<MlbSeasonSplit> splits = client.getLeagueSeasonStats(MlbClient.Group.PITCHING, 2026);

        // then
        MlbSeasonSplit go = splits.stream().filter(s -> s.player().id() == 808970L).findFirst().orElseThrow();
        assertThat(go.stat().inningsPitched()).isEqualTo("4.0");
        assertThat(go.stat().battersFaced()).isEqualTo(22);
        assertThat(go.stat().strikeOuts()).isEqualTo(5);
        assertThat(go.stat().baseOnBalls()).isEqualTo(2);
        assertThat(go.stat().era()).isEqualTo("9.00");
        assertThat(go.stat().gamesPlayed()).isEqualTo(4);
    }

    @Test
    @DisplayName("연도별 기록에서 이적한 해는 팀별 두 줄과 합친 한 줄로 읽는다")
    void readsYearByYearWithTradedSeason() {
        // given
        server.expect(requestTo(allOf(containsString("/api/v1/people/673490/stats"), containsString("stats=yearByYear"),
                        containsString("group=hitting"), containsString("sportId=1"))))
                .andRespond(withSuccess(fixture("yearbyyear-hitting-673490.json"), MediaType.APPLICATION_JSON));

        // when
        List<MlbSeasonSplit> splits = client.getYearByYear(673490, MlbClient.Group.HITTING);

        // then
        assertThat(splits).hasSize(8);
        List<MlbSeasonSplit> traded = splits.stream().filter(s -> "2025".equals(s.season())).toList();
        assertThat(traded).extracting(s -> s.team() == null ? null : s.team().id()).containsExactly(139L, 144L, null);
        MlbSeasonSplit combined = traded.get(2);
        assertThat(combined.combined()).isTrue();
        assertThat(combined.stat().plateAppearances()).isEqualTo(191);
        assertThat(combined.stat().gamesPlayed()).isEqualTo(48);
        assertThat(combined.stat().avg()).isEqualTo(".234");
        assertThat(combined.stat().ops()).isEqualTo(".649");
        assertThat(combined.stat().homeRuns()).isEqualTo(5);
    }

    @Test
    @DisplayName("MLB에 없는 경기나 팀을 물으면 빈 값으로 읽는다")
    void notFoundIsNull() {
        // given
        server.expect(requestTo(containsString("/api/v1/game/1/boxscore"))).andRespond(withStatus(HttpStatus.NOT_FOUND));
        server.expect(requestTo(containsString("/api/v1/teams/2"))).andRespond(withStatus(HttpStatus.NOT_FOUND));

        // when // then
        assertThat(client.getBoxscore(1)).isNull();
        assertThat(client.getTeam(2)).isNull();
    }

    @Test
    @DisplayName("MLB가 403이나 429로 막으면 차단으로 알리고 다시 시도하지 않는다")
    void forbiddenAndTooManyRequestsStopTheRun() {
        // given
        server.expect(requestTo(containsString("/api/v1/people"))).andRespond(withStatus(HttpStatus.FORBIDDEN));
        server.expect(requestTo(containsString("/api/v1/teams/1"))).andRespond(withStatus(HttpStatus.TOO_MANY_REQUESTS));

        // when // then
        assertThatThrownBy(() -> client.getPeople(List.of(1L))).isInstanceOf(MlbBlockedException.class);
        assertThatThrownBy(() -> client.getTeam(1)).isInstanceOf(MlbBlockedException.class);
        assertThat(client.requestCount()).isEqualTo(2); // 다시 시도하지 않는다
    }

    @Test
    @DisplayName("서버 오류나 연결 끊김은 차단으로 보지 않고 다시 시도하지 않는다")
    void otherFailuresAreNotBlocked() {
        // given
        server.expect(requestTo(containsString("/api/v1/game/1/boxscore"))).andRespond(withStatus(HttpStatus.BAD_GATEWAY));
        server.expect(requestTo(containsString("/api/v1/game/2/boxscore")))
                .andRespond(withException(new IOException("connection reset")));

        // when // then
        assertThatThrownBy(() -> client.getBoxscore(1))
                .isInstanceOf(MlbApiException.class).isNotInstanceOf(MlbBlockedException.class);
        assertThatThrownBy(() -> client.getBoxscore(2))
                .isInstanceOf(MlbApiException.class).isNotInstanceOf(MlbBlockedException.class);
        server.verify(); // 다시 시도하지 않는다
    }

    @Test
    @DisplayName("MLB에 연달아 요청하면 사이에 1초 이상 기다린다")
    void waitsOneSecondBetweenRequests() {
        // given
        server.expect(requestTo(containsString("/api/v1/teams/1960")))
                .andRespond(withSuccess(fixture("team-1960.json"), MediaType.APPLICATION_JSON));
        server.expect(requestTo(containsString("/api/v1/teams/1960")))
                .andRespond(withSuccess(fixture("team-1960.json"), MediaType.APPLICATION_JSON));

        // when
        client.getTeam(1960);
        long first = now[0];
        client.getTeam(1960);

        // then
        assertThat(now[0] - first).isGreaterThanOrEqualTo(SECOND);
        assertThat(client.requestCount()).isEqualTo(2);
    }

    private static String fixture(String name) {
        try {
            return new ClassPathResource("mlb/" + name).getContentAsString(StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }
}
