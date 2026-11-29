package com.korleaguer.api;

import com.korleaguer.support.PhotoFiles;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;

import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.everyItem;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.head;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** 샘플 모드로 앱을 띄우면(시작할 때 자동 수집) API가 샘플 데이터를 돌려주는지 확인한다. */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class ApiIntegrationTest {

    // 사진은 우리가 호스팅한다(/photos/mlb-{MLB 선수 번호}, PhotoStore가 원본을 한 번 받아 둔다)
    private static final String PHOTO_PREFIX = "/photos/mlb-";
    private static final String PHOTO_SUFFIX = "";
    private static final String JUNG_HOO_PHOTO = PHOTO_PREFIX + "808982" + PHOTO_SUFFIX;

    @Autowired
    private MockMvc mockMvc;

    // 지금을 2026-11-01로 고정: 최근 24시간 경기가 없어 마지막 경기일(9월 27일)로 대신한다.
    @TestConfiguration
    static class FixedClock {
        @Bean
        @Primary
        Clock fixedClock() {
            return Clock.fixed(Instant.parse("2026-11-01T11:00:00Z"), ZoneOffset.UTC);
        }
    }

    @Test
    @DisplayName("최근 경기가 없으면 홈이 마지막 경기일 기록과 시즌 순위를 준다")
    void homeIsNotEmptyAfterSampleIngest() throws Exception {
        // when // then
        mockMvc.perform(get("/api/home"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.dataMode").value("sample"))
                .andExpect(jsonPath("$.statsAvailable").value(true))
                .andExpect(jsonPath("$.season").value(2026))
                .andExpect(jsonPath("$.generatedAt").value("2026-11-01T11:00:00Z"))
                .andExpect(jsonPath("$.recent.isFallback").value(true))
                .andExpect(jsonPath("$.recent.dateKst").value("2026-09-27"))
                .andExpect(jsonPath("$.recent.lines", hasSize(6)))
                .andExpect(jsonPath("$.recent.lines[0].nameKo").value("이정후"))
                .andExpect(jsonPath("$.recent.lines[0].startTimeKst").value("2026-09-27T05:05:00+09:00"))
                .andExpect(jsonPath("$.recent.lines[0].teamKo").value("샌프란시스코"))
                .andExpect(jsonPath("$.recent.lines[0].teamAbbr").value("SF"))
                .andExpect(jsonPath("$.recent.lines[0].opponentKo").value("콜로라도"))
                .andExpect(jsonPath("$.recent.lines[0].opponentAbbr").value("COL"))
                .andExpect(jsonPath("$.recent.lines[0].photoUrl").value(JUNG_HOO_PHOTO))
                .andExpect(jsonPath("$.recent.lines[?(@.nameKo == '고우석')].photoUrl")
                        .value(contains(PHOTO_PREFIX + "808970" + PHOTO_SUFFIX)))
                .andExpect(jsonPath("$.recent.lines[0].result").value("W"))
                .andExpect(jsonPath("$.recent.lines[0].summary").value("4타수 2안타(2루타 1) 1홈런 2타점 1볼넷"))
                // 같은 경기 숫자(그래프용)
                .andExpect(jsonPath("$.recent.lines[0].batting.atBats").value(4))
                .andExpect(jsonPath("$.recent.lines[0].batting.hits").value(2))
                .andExpect(jsonPath("$.recent.lines[0].batting.homeRuns").value(1))
                .andExpect(jsonPath("$.recent.lines[0].pitching").doesNotExist())
                .andExpect(jsonPath("$.recent.lines[0].lineup").value("STARTER"))
                // 홈 최근 경기 줄도 같은 경기 줄이라 경기 종류가 있다(이슈 #190). 칸이 빠지면 빈 목록이 되므로 6줄 모두 값이 있는지 개수도 본다
                .andExpect(jsonPath("$.recent.lines[*].seasonType", hasSize(6)))
                .andExpect(jsonPath("$.recent.lines[*].seasonType").value(everyItem(is("REGULAR"))))
                .andExpect(jsonPath("$.recent.lines[?(@.nameKo == '고우석')].lineup").value(contains("SUB")))
                .andExpect(jsonPath("$.recent.lines[?(@.nameKo == '김혜성')].lineup").value(contains(nullValue())))
                .andExpect(jsonPath("$.recent.lines[?(@.nameKo == '김혜성')].batting").value(contains(nullValue())))
                .andExpect(jsonPath("$.recent.lines[?(@.nameKo == '김혜성')].played").value(contains(false)))
                .andExpect(jsonPath("$.recent.lines[?(@.nameKo == '김혜성')].summary").value(contains("결장")))
                .andExpect(jsonPath("$.recent.lines[?(@.nameKo == '고우석')].summary")
                        .value(contains("⅔이닝 2피안타 2실점(2자책) 1볼넷 · 패")))
                .andExpect(jsonPath("$.recent.lines[?(@.nameKo == '고우석')].pitching.outs").value(contains(2)))
                .andExpect(jsonPath("$.recent.lines[?(@.nameKo == '고우석')].pitching.loss").value(contains(true)))
                // 3경기 × 0.5 = 2타석이지만 최소 10타석, 아웃은 최소 15(5이닝)
                .andExpect(jsonPath("$.ranking.teamGames").value(3))
                .andExpect(jsonPath("$.ranking.minPlateAppearances").value(10))
                .andExpect(jsonPath("$.ranking.minOuts").value(15))
                .andExpect(jsonPath("$.ranking.minInningsText").value("5"))
                .andExpect(jsonPath("$.hitters", hasSize(5)))
                // 순위 기준(10타석)을 채운 선수 먼저 타율 순, 못 채운 선수는 그 뒤에 타율 순.
                // 김혜성(8타석 .429)은 타율이 가장 높아도 기준을 채운 이정후(14타석 .417) 뒤로 간다.
                .andExpect(jsonPath("$.hitters[*].nameKo").value(contains("이정후", "송성문", "김하성", "김혜성", "배지환")))
                .andExpect(jsonPath("$.hitters[0].plateAppearances").value(14))
                .andExpect(jsonPath("$.hitters[3].plateAppearances").value(8))
                .andExpect(jsonPath("$.hitters[3].avg").value(0.429))
                .andExpect(jsonPath("$.hitters[3].teamAbbr").value("LAD"))
                .andExpect(jsonPath("$.hitters[3].photoUrl").value(PHOTO_PREFIX + "808975" + PHOTO_SUFFIX))
                // 마이너 경기 수(샘플은 지어낸 값): 김혜성 2 < 메이저 경기라 주로 메이저, 배지환은 주로 마이너
                .andExpect(jsonPath("$.hitters[3].minorGames").value(2))
                .andExpect(jsonPath("$.hitters[3].mainlyMinors").value(false))
                .andExpect(jsonPath("$.hitters[4].minorGames").value(20))
                .andExpect(jsonPath("$.hitters[4].mainlyMinors").value(true))
                .andExpect(jsonPath("$.pitchers", hasSize(1)))
                .andExpect(jsonPath("$.pitchers[0].nameKo").value("고우석"))
                .andExpect(jsonPath("$.pitchers[0].teamAbbr").value("MIN"))
                .andExpect(jsonPath("$.pitchers[0].photoUrl").value(PHOTO_PREFIX + "808970" + PHOTO_SUFFIX))
                .andExpect(jsonPath("$.pitchers[0].outs").value(5))
                .andExpect(jsonPath("$.pitchers[0].inningsText").value("1⅔"))
                .andExpect(jsonPath("$.pitchers[0].era").value(10.8))
                .andExpect(jsonPath("$.pitchers[0].minorGames").value(12))
                .andExpect(jsonPath("$.pitchers[0].mainlyMinors").value(true));
    }

    @Test
    @DisplayName("비시즌 홈은 선수별 시즌 성적표와 MLB 안 위치를 준다")
    void offSeasonHomeCarriesSeasonReports() throws Exception {
        // when // then
        // 지표를 아직 받지 않았어도(앱 시작 때 따라잡기는 받지 않는다) 경기별 기록의 양으로 성적표를 만든다
        mockMvc.perform(get("/api/home"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.offseason.playerIds", hasSize(6)))
                .andExpect(jsonPath("$.offseason.report").isArray())
                .andExpect(jsonPath("$.offseason.report[0].playerId").isNumber())
                .andExpect(jsonPath("$.offseason.report[0].tier").isString())
                .andExpect(jsonPath("$.offseason.report[0].label").isString())
                .andExpect(jsonPath("$.offseason.report[0].headline").isString())
                .andExpect(jsonPath("$.offseason.report[0].level").isString())
                .andExpect(jsonPath("$.offseason.report[0].stories").doesNotExist())
                .andExpect(jsonPath("$.offseason.report[0].months").isArray())
                .andExpect(jsonPath("$.offseason.report[0].winterMoves").isArray())
                // 목록 한 줄의 시즌 wRC+·ERA+와 그 숫자의 단계(이슈 #179). 모르면 null로 온다(칸은 늘 있다)
                .andExpect(jsonPath("$.offseason.report[0].wrcPlus").hasJsonPath())
                .andExpect(jsonPath("$.offseason.report[0].eraPlus").hasJsonPath())
                .andExpect(jsonPath("$.offseason.report[0].statLevelKo").hasJsonPath())
                // 펼친 카드의 'MLB 안 위치'는 선수 화면 saber와 같은 값이다(이슈 #179): 이정후(1)는 타자 값·위치,
                // 고우석(5)은 투수 값(10이닝 미만이라 위치 null)
                .andExpect(jsonPath("$.offseason.report[?(@.playerId == 1)].saber.wrcPlus").value(contains(101.8)))
                .andExpect(jsonPath("$.offseason.report[?(@.playerId == 1)].saber.percentiles.batting")
                        .value(contains(55)))
                .andExpect(jsonPath("$.offseason.report[?(@.playerId == 5)].saber.eraMinus").value(contains(216.1)))
                .andExpect(jsonPath("$.offseason.report[?(@.playerId == 5)].saber.percentiles")
                        .value(contains(nullValue())));
    }

    @Test
    @DisplayName("홈 타자 순위에 시즌 타수와 출루율·장타율·OPS가 나온다")
    void hitterSeasonTotals() throws Exception {
        // when // then
        // 이정후: 12타수 5안타(2루타 2, 홈런 1) 2볼넷 → .417 / .500 / .833 / 1.333
        mockMvc.perform(get("/api/home"))
                .andExpect(jsonPath("$.hitters[?(@.nameKo == '이정후')].atBats").value(contains(12)))
                .andExpect(jsonPath("$.hitters[?(@.nameKo == '이정후')].obp").value(contains(0.5)))
                .andExpect(jsonPath("$.hitters[?(@.nameKo == '이정후')].slg").value(contains(0.833)))
                .andExpect(jsonPath("$.hitters[?(@.nameKo == '이정후')].ops").value(contains(1.333)));
    }

    @Test
    @DisplayName("선수 목록이 이름·포지션·소속팀·나이·등번호를 준다")
    void playersList() throws Exception {
        // when // then
        mockMvc.perform(get("/api/players"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.players", hasSize(6)))
                .andExpect(jsonPath("$.players[0].nameKo").value("이정후"))
                .andExpect(jsonPath("$.players[0].nameEn").value("Jung Hoo Lee"))
                .andExpect(jsonPath("$.players[0].role").value("HITTER"))
                .andExpect(jsonPath("$.players[0].position").value("Center Fielder"))
                .andExpect(jsonPath("$.players[0].positionKo").value("중견수"))
                .andExpect(jsonPath("$.players[0].teamKo").value("샌프란시스코"))
                .andExpect(jsonPath("$.players[0].teamAbbr").value("SF"))
                .andExpect(jsonPath("$.players[0].photoUrl").value(JUNG_HOO_PHOTO))
                // 생년월일 1998-08-20, 한국 시간 2026-11-01 기준 만 28세
                .andExpect(jsonPath("$.players[0].age").value(28))
                .andExpect(jsonPath("$.players[0].jersey").value("51"))
                .andExpect(jsonPath("$.players[4].nameKo").value("고우석"))
                .andExpect(jsonPath("$.players[4].role").value("PITCHER"))
                // MLB 주 포지션은 투수(P)만 알려 준다(선발·구원 구분 없음).
                .andExpect(jsonPath("$.players[4].positionKo").value("투수"))
                .andExpect(jsonPath("$.players[4].jersey").value(nullValue()));
    }

    @Test
    @DisplayName("마이너에 있는 선수는 목록에 마이너 팀과 소속 MLB 구단이 함께 나온다")
    void playersListHasLevel() throws Exception {
        // when // then
        // 샘플 MLB 데이터(sample/mlb.json): 고우석만 마이너(St. Paul Saints, 트리플A), 나머지는 메이저
        mockMvc.perform(get("/api/players"))
                .andExpect(jsonPath("$.players[0].level").value("MLB"))
                .andExpect(jsonPath("$.players[0].levelTeam").value("San Francisco Giants"))
                .andExpect(jsonPath("$.players[4].nameKo").value("고우석"))
                .andExpect(jsonPath("$.players[4].level").value("MINORS"))
                .andExpect(jsonPath("$.players[4].levelTeam").value("St. Paul Saints"))
                // 마이너 팀에 있으면 소속(teamAbbr)은 그 팀의 MLB 구단이다.
                .andExpect(jsonPath("$.players[4].teamAbbr").value("MIN"))
                .andExpect(jsonPath("$.players[*].level").value(contains("MLB", "MLB", "MLB", "MLB", "MINORS", "MLB")));
    }

    @Test
    @DisplayName("선수 페이지 이동 기록은 한국어로 최신순이고 없으면 빈 목록이다")
    void playerPageMoves() throws Exception {
        // when // then
        // 고우석: 상태 변경 줄(roster status changed)은 빠지고 최신순 4줄
        mockMvc.perform(get("/api/players/5"))
                // 선수 페이지도 목록과 같이 지금 단계를 준다.
                .andExpect(jsonPath("$.player.level").value("MINORS"))
                .andExpect(jsonPath("$.player.levelTeam").value("St. Paul Saints"))
                .andExpect(jsonPath("$.moves", hasSize(4)))
                .andExpect(jsonPath("$.moves[*].date").value(contains("2026-10-06", "2026-10-02", "2026-09-20", "2026-03-24")))
                .andExpect(jsonPath("$.moves[0].typeCode").value("OUT"))
                .andExpect(jsonPath("$.moves[0].labelKo").value("마이너 이관(아웃라이트)"))
                .andExpect(jsonPath("$.moves[0].fromTeam").value("미네소타"))
                // 트리플A 팀은 한국어 지명과 단계(minor-teams.yml, 이슈 #183). 선수의 levelTeam은 MLB 이름 그대로다
                .andExpect(jsonPath("$.moves[0].toTeam").value("세인트폴(트리플A)"))
                .andExpect(jsonPath("$.moves[0].toLevel").value("MINORS"))
                .andExpect(jsonPath("$.moves[1].labelKo").value("지명 할당(DFA)"))
                .andExpect(jsonPath("$.moves[1].fromTeam").value(nullValue()))
                .andExpect(jsonPath("$.moves[1].toTeam").value("미네소타"))
                .andExpect(jsonPath("$.moves[1].toLevel").value("MLB"))
                .andExpect(jsonPath("$.moves[2].labelKo").value("메이저 콜업"))
                .andExpect(jsonPath("$.moves[2].fromTeam").value("세인트폴(트리플A)"))
                .andExpect(jsonPath("$.moves[3].labelKo").value("마이너 강등(옵션)"));

        // 부상자 명단 등재·해제(상태 변경 줄 중 남기는 것)
        mockMvc.perform(get("/api/players/2"))
                .andExpect(jsonPath("$.moves[*].labelKo").value(contains("부상자 명단 해제", "부상자 명단 등재")))
                .andExpect(jsonPath("$.moves[0].toTeam").value("LA 다저스"));
        // 트레이드: 양쪽 다 MLB 구단이면 한글 이름
        mockMvc.perform(get("/api/players/6"))
                .andExpect(jsonPath("$.moves[0].labelKo").value("트레이드"))
                .andExpect(jsonPath("$.moves[0].fromTeam").value("피츠버그"))
                .andExpect(jsonPath("$.moves[0].toTeam").value("밀워키"));
        // 이동 기록이 없으면 빈 목록
        mockMvc.perform(get("/api/players/1"))
                .andExpect(jsonPath("$.moves", hasSize(0)));
    }

    @Test
    @DisplayName("선수 페이지가 MLB 선수 정보의 영문 이름·출생지·소속팀·포지션을 준다")
    void playerInfoComesFromMlbPeople() throws Exception {
        // when // then
        // 샘플 MLB 선수 정보: 출생지 Nagoya, Japan(birthCity, birthCountry), 주 포지션 CF
        mockMvc.perform(get("/api/players/1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.player.nameEn").value("Jung Hoo Lee"))
                .andExpect(jsonPath("$.player.birthPlace").value("Nagoya, Japan"))
                .andExpect(jsonPath("$.player.teamAbbr").value("SF"))
                .andExpect(jsonPath("$.player.teamEn").value("San Francisco Giants"))
                .andExpect(jsonPath("$.player.position").value("Center Fielder"))
                .andExpect(jsonPath("$.hitting.photoUrl").value(JUNG_HOO_PHOTO));
    }

    @Test
    @DisplayName("선수 페이지가 키·몸무게·투타·데뷔 연도와 KBO 시절 사진을 준다")
    void playerProfile() throws Exception {
        // when // then
        mockMvc.perform(get("/api/players/1"))
                .andExpect(jsonPath("$.player.photoUrl").value(JUNG_HOO_PHOTO))
                .andExpect(jsonPath("$.player.mlbUrl").value("https://www.mlb.com/player/808982"))
                // 과거 소속팀(KBO) 시절 공식 사진: 명단의 kbo-id·career-photos, MLB 사진과 같은 틀의 편집본(우리가 호스팅)
                .andExpect(jsonPath("$.player.careerPhotos[0].teamKo").value("키움 히어로즈"))
                .andExpect(jsonPath("$.player.careerPhotos[0].years").value("2017–2023"))
                .andExpect(jsonPath("$.player.careerPhotos[0].photoUrl").value("/photos/career-67341-2023?v=" + PhotoFiles.version("career-67341-2023.png")))
                .andExpect(jsonPath("$.player.jersey").value("51"))
                .andExpect(jsonPath("$.player.birthDate").value("1998-08-20"))
                .andExpect(jsonPath("$.player.age").value(28))
                .andExpect(jsonPath("$.player.heightCm").value(188))
                .andExpect(jsonPath("$.player.weightKg").value(86))
                .andExpect(jsonPath("$.player.batsThrowsKo").value("우투좌타"))
                .andExpect(jsonPath("$.player.debutYear").value(2024))
                .andExpect(jsonPath("$.player.careerKo").value("넥센·키움 히어로즈 (2017–2023)"));
    }

    @Test
    @DisplayName("선수 페이지가 언제 만든 데이터인지 시각을 준다")
    void playerPageSaysWhenItWasMade() throws Exception {
        // when // then
        // 홈·내 선수와 같은 꼴(UTC, 초 단위): 웹이 시즌 성적 제목 옆에 '기준 …'으로 보인다(이슈 #184)
        mockMvc.perform(get("/api/players/1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.generatedAt").value("2026-11-01T11:00:00Z"));
        mockMvc.perform(get("/api/players/5"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.generatedAt").value("2026-11-01T11:00:00Z"));
    }

    @Test
    @DisplayName("등번호 없는 투수는 등번호만 비고 나이·키·몸무게는 나온다")
    void pitcherProfileWithoutJersey() throws Exception {
        // when // then
        // 고우석: 등번호(primaryNumber) 없음, 키 5' 11", 몸무게 198
        mockMvc.perform(get("/api/players/5"))
                .andExpect(jsonPath("$.player.birthDate").value("1998-08-06"))
                .andExpect(jsonPath("$.player.age").value(28))
                .andExpect(jsonPath("$.player.jersey").value(nullValue()))
                .andExpect(jsonPath("$.player.heightCm").value(180))
                .andExpect(jsonPath("$.player.weightKg").value(90))
                .andExpect(jsonPath("$.player.batsThrowsKo").value("우투우타"))
                .andExpect(jsonPath("$.player.debutYear").value(2026))
                .andExpect(jsonPath("$.player.mlbUrl").value("https://www.mlb.com/player/808970"))
                .andExpect(jsonPath("$.player.careerKo").value("LG 트윈스 (2017–2023)"))
                .andExpect(jsonPath("$.pitching.photoUrl").value(PHOTO_PREFIX + "808970" + PHOTO_SUFFIX))
                .andExpect(jsonPath("$.games[0].photoUrl").value(PHOTO_PREFIX + "808970" + PHOTO_SUFFIX))
                .andExpect(jsonPath("$.games[0].opponentAbbr").value("KC"));
    }

    @Test
    @DisplayName("투수 페이지에 타격 칸은 없고 세이브가 나오며 첫 등판 전 경기는 빠진다")
    void pitcherPage() throws Exception {
        // when // then
        mockMvc.perform(get("/api/players/5"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.player.nameKo").value("고우석"))
                .andExpect(jsonPath("$.player.teamEn").value("Minnesota Twins"))
                .andExpect(jsonPath("$.player.teamAbbr").value("MIN"))
                .andExpect(jsonPath("$.player.positionKo").value("투수"))
                .andExpect(jsonPath("$.player.birthPlace").value("Incheon, South Korea"))
                .andExpect(jsonPath("$.hitting").doesNotExist())
                .andExpect(jsonPath("$.pitching.saves").value(1))
                // 첫 등판(4002) 전 경기(4001)는 뛴 기간 밖이라 줄을 만들지 않는다.
                .andExpect(jsonPath("$.games", hasSize(2)))
                .andExpect(jsonPath("$.games[0].gameId").value(4003))
                .andExpect(jsonPath("$.games[1].summary").value("1이닝 1피안타 무실점 2탈삼진 · 세"));
    }

    @Test
    @DisplayName("출전한 두 경기 사이에 빠진 경기는 결장으로 나온다")
    void absenceBetweenAppearances() throws Exception {
        // when // then
        // 배지환: 5001 출전, 5002 결장, 5003 출전
        mockMvc.perform(get("/api/players/6"))
                .andExpect(jsonPath("$.games", hasSize(3)))
                .andExpect(jsonPath("$.games[1].gameId").value(5002))
                .andExpect(jsonPath("$.games[1].played").value(false))
                .andExpect(jsonPath("$.games[1].summary").value("결장"));
    }

    @Test
    @DisplayName("경기마다 선발·교체가 나오고 결장한 경기는 비어 있다")
    void lineupPerGame() throws Exception {
        // when // then
        // 김혜성: 2003 결장(null), 2002 선발, 2001 교체(타순 901)
        mockMvc.perform(get("/api/players/2"))
                .andExpect(jsonPath("$.games[*].gameId").value(contains(2003, 2002, 2001)))
                .andExpect(jsonPath("$.games[*].lineup").value(contains(nullValue(), is("STARTER"), is("SUB"))))
                // 경기 종류(이슈 #190): 샘플 경기는 모두 정규시즌. 결장 줄도 그 경기의 종류다
                .andExpect(jsonPath("$.games[*].seasonType").value(contains("REGULAR", "REGULAR", "REGULAR")));
    }

    @Test
    @DisplayName("타자 페이지 경기마다 타석·2루타·3루타·삼진까지 나온다")
    void playerPageGameBattingDetails() throws Exception {
        // when // then
        // 타격 흐름 그래프(웹이 경기별 누적 wRC+를 계산)에 쓰는 칸. 이정후 9/26(1003): 5타석 4타수 2안타(2루타 1, 홈런 1)
        mockMvc.perform(get("/api/players/1"))
                .andExpect(jsonPath("$.games[0].gameId").value(1003))
                .andExpect(jsonPath("$.games[0].batting.plateAppearances").value(5))
                .andExpect(jsonPath("$.games[0].batting.doubles").value(1))
                .andExpect(jsonPath("$.games[0].batting.triples").value(0))
                .andExpect(jsonPath("$.games[0].batting.hitByPitch").value(0))
                .andExpect(jsonPath("$.games[0].batting.sacFlies").value(0))
                .andExpect(jsonPath("$.games[0].batting.strikeouts").value(0))
                .andExpect(jsonPath("$.games[1].batting.strikeouts").value(1));
    }

    @Test
    @DisplayName("타자 페이지가 MLB 안 위치와 시즌 표를 주고 4타석뿐이면 위치를 비운다")
    void hitterPageHasLeaguePositionSeasonsAndNews() throws Exception {
        // when // then
        // 샘플 리그(우리 선수 2026 MLB 값 + 지어낸 선수)와 견준 이정후. 실제 MLB 전체로는 40·59·60·20이다.
        mockMvc.perform(get("/api/players/1"))
                .andExpect(jsonPath("$.saber.season").value(2026))
                .andExpect(jsonPath("$.saber.war").value(0.97))
                .andExpect(jsonPath("$.saber.poolSize").value(228))
                .andExpect(jsonPath("$.saber.plateAppearances").value(579))
                .andExpect(jsonPath("$.saber.wrcPlus").value(101.8))
                .andExpect(jsonPath("$.saber.batting").value(1.25))
                .andExpect(jsonPath("$.saber.baseRunning").value(0.68))
                .andExpect(jsonPath("$.saber.fielding").value(-11.26))
                .andExpect(jsonPath("$.saber.percentiles.overall").value(36))
                .andExpect(jsonPath("$.saber.percentiles.batting").value(55))
                .andExpect(jsonPath("$.saber.percentiles.baseRunning").value(56))
                .andExpect(jsonPath("$.saber.percentiles.fielding").value(11))
                .andExpect(jsonPath("$.saber.eraMinus").doesNotExist())
                // 지난 시즌 표: 최신 시즌부터, 지표는 소수 첫째 자리
                .andExpect(jsonPath("$.seasons[*].season").value(contains(2026, 2025, 2024)))
                .andExpect(jsonPath("$.seasons[0].teamKo").value("샌프란시스코"))
                .andExpect(jsonPath("$.seasons[0].games").value(143))
                .andExpect(jsonPath("$.seasons[0].plateAppearances").value(579))
                .andExpect(jsonPath("$.seasons[0].avg").value(0.276))
                .andExpect(jsonPath("$.seasons[0].homeRuns").value(10))
                .andExpect(jsonPath("$.seasons[0].ops").value(0.724))
                .andExpect(jsonPath("$.seasons[0].wrcPlus").value(101.8))
                .andExpect(jsonPath("$.seasons[0].war").value(1.0))
                .andExpect(jsonPath("$.seasons[1].wrcPlus").value(107.0))
                .andExpect(jsonPath("$.seasons[2].war").value(nullValue()))
                // 테스트는 기사를 모으지 않는다
                .andExpect(jsonPath("$.news", hasSize(0)));

        // 4타석(50타석 미만): 값은 나오고 위치는 null
        mockMvc.perform(get("/api/players/6"))
                .andExpect(jsonPath("$.saber.plateAppearances").value(4))
                .andExpect(jsonPath("$.saber.percentiles").value(nullValue()));
    }

    @Test
    @DisplayName("투수 페이지가 시즌 지표와 시즌 표를 주고 4이닝뿐이면 위치를 비운다")
    void pitcherPageHasLeaguePositionAndSeasons() throws Exception {
        // when // then
        // 고우석 4이닝: K% 5/22, BB% 2/22. 10이닝 미만이라 위치는 null
        mockMvc.perform(get("/api/players/5"))
                .andExpect(jsonPath("$.saber.inningsOuts").value(12))
                .andExpect(jsonPath("$.saber.eraMinus").value(216.1))
                .andExpect(jsonPath("$.saber.eraPlus").value(46.3))
                .andExpect(jsonPath("$.saber.fipMinus").value(209.7))
                .andExpect(jsonPath("$.saber.strikeoutRate").value(22.7))
                .andExpect(jsonPath("$.saber.walkRate").value(9.1))
                .andExpect(jsonPath("$.saber.war").value(-0.14))
                .andExpect(jsonPath("$.saber.poolSize").value(218))
                .andExpect(jsonPath("$.saber.percentiles").value(nullValue()))
                .andExpect(jsonPath("$.saber.plateAppearances").doesNotExist())
                .andExpect(jsonPath("$.seasons", hasSize(1)))
                .andExpect(jsonPath("$.seasons[0].teamKo").value("미네소타"))
                .andExpect(jsonPath("$.seasons[0].games").value(4))
                .andExpect(jsonPath("$.seasons[0].inningsOuts").value(12))
                .andExpect(jsonPath("$.seasons[0].era").value(9.0))
                .andExpect(jsonPath("$.seasons[0].strikeouts").value(5))
                .andExpect(jsonPath("$.seasons[0].eraMinus").value(216.1))
                .andExpect(jsonPath("$.seasons[0].war").value(-0.1))
                .andExpect(jsonPath("$.seasons[0].avg").doesNotExist());
    }

    @Test
    @DisplayName("마이너 경기가 상대·점수·기록과 함께 최신순으로 나오고 없으면 빈 목록이다")
    void playerPageHasMinorGamesNewestFirst() throws Exception {
        // when // then
        // 고우석: 샘플 마이너 등판 12경기(9/9 ~ 9/20, 지어낸 값). 일정은 PlayerRefresher가 경기 번호로 묶어 받았다.
        // 맨 위 9/20 경기: 세인트폴 원정, 상대 아이오와, 6:4 승, 미국 저녁 7시 5분 = 한국 다음 날 08:05
        mockMvc.perform(get("/api/players/5"))
                .andExpect(jsonPath("$.minorGames", hasSize(12)))
                .andExpect(jsonPath("$.minorGames[0].gamePk").value(11_608_970_011L))
                .andExpect(jsonPath("$.minorGames[0].startTimeKst").value("2026-09-21T08:05:00+09:00"))
                .andExpect(jsonPath("$.minorGames[0].level").value("AAA"))
                .andExpect(jsonPath("$.minorGames[0].levelKo").value("트리플A"))
                .andExpect(jsonPath("$.minorGames[0].teamId").value(1960))
                .andExpect(jsonPath("$.minorGames[0].teamKo").value("세인트폴"))
                .andExpect(jsonPath("$.minorGames[0].opponentId").value(451))
                .andExpect(jsonPath("$.minorGames[0].opponentKo").value("아이오와"))
                .andExpect(jsonPath("$.minorGames[0].home").value(false))
                .andExpect(jsonPath("$.minorGames[0].teamScore").value(6))
                .andExpect(jsonPath("$.minorGames[0].opponentScore").value(4))
                .andExpect(jsonPath("$.minorGames[0].result").value("W"))
                .andExpect(jsonPath("$.minorGames[0].summary").value("1이닝 무피안타 무실점 2탈삼진"))
                .andExpect(jsonPath("$.minorGames[0].pitching.outs").value(3))
                .andExpect(jsonPath("$.minorGames[0].pitching.inningsText").value("1"))
                .andExpect(jsonPath("$.minorGames[0].batting").value(nullValue()))
                .andExpect(jsonPath("$.minorGames[11].startTimeKst").value("2026-09-10T08:05:00+09:00"))
                // 마이너 경기는 정규시즌 줄만 저장한다(이슈 #190). 12줄 모두 값이 있는지 개수도 본다
                .andExpect(jsonPath("$.minorGames[*].seasonType", hasSize(12)))
                .andExpect(jsonPath("$.minorGames[*].seasonType").value(everyItem(is("REGULAR"))));

        // 김혜성: 지금 팀이 마이너가 아니라 샘플 팀(표에 없음, 지명도 없음)이라 팀 이름을 그대로 쓴다. 9/20 4타수 무안타, 2:4 패
        mockMvc.perform(get("/api/players/2"))
                .andExpect(jsonPath("$.minorGames", hasSize(2)))
                .andExpect(jsonPath("$.minorGames[0].teamKo").value("샘플 트리플A 팀"))
                .andExpect(jsonPath("$.minorGames[0].opponentKo").value("톨레도"))
                .andExpect(jsonPath("$.minorGames[0].teamScore").value(2))
                .andExpect(jsonPath("$.minorGames[0].opponentScore").value(4))
                .andExpect(jsonPath("$.minorGames[0].result").value("L"))
                .andExpect(jsonPath("$.minorGames[0].summary").value("4타수 무안타"))
                .andExpect(jsonPath("$.minorGames[0].batting.atBats").value(4))
                .andExpect(jsonPath("$.minorGames[0].batting.plateAppearances").value(4))
                .andExpect(jsonPath("$.minorGames[0].pitching").value(nullValue()));

        // 이정후: 마이너 경기가 없으면 빈 목록(null 아님)
        mockMvc.perform(get("/api/players/1"))
                .andExpect(jsonPath("$.minorGames").isArray())
                .andExpect(jsonPath("$.minorGames", hasSize(0)));
    }

    @Test
    @DisplayName("없는 선수를 열면 404와 선수를 찾지 못했다는 오류를 준다")
    void unknownPlayerIs404() throws Exception {
        // when // then
        mockMvc.perform(get("/api/players/999999"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error").value("player not found"));
    }

    @Test
    @DisplayName("선수가 있는지만 물으면 본문 없이 200이나 404, 숫자가 아니면 400을 준다")
    void headAnswersOnlyWhetherThePlayerExists() throws Exception {
        // when // then
        // 웹이 선수 화면을 열 때마다 먼저 묻는다. 본문 없이 상태만(있으면 200, 없으면 404)
        mockMvc.perform(head("/api/players/1"))
                .andExpect(status().isOk())
                .andExpect(content().string(""));
        mockMvc.perform(head("/api/players/999999"))
                .andExpect(status().isNotFound())
                .andExpect(content().string(""));
        // 숫자가 아닌 id는 GET처럼 400(404 아님). 웹 proxy는 이런 주소를 api에 묻지 않고 바로 404를 준다(lib/ids)
        mockMvc.perform(head("/api/players/abc")).andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("수집은 관리 토큰이 없으면 403으로 막고, 토큰이 있으면 끝까지 한다")
    void adminNeedsToken() throws Exception {
        // when // then
        mockMvc.perform(post("/admin/ingest/games").param("date", "2026-09-26"))
                .andExpect(status().isForbidden());

        mockMvc.perform(post("/admin/ingest/games").param("date", "2026-09-26")
                        .header("X-Admin-Token", "test-admin-token"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.kind").value("GAMES"))
                .andExpect(jsonPath("$.status").value("SUCCESS"));
    }

    @Test
    @DisplayName("로컬 웹 주소에서 온 요청은 열고 다른 주소에서 온 요청은 403으로 막는다")
    void corsAllowsLocalWebOnly() throws Exception {
        // when // then
        mockMvc.perform(get("/api/players").header("Origin", "http://localhost:3000"))
                .andExpect(header().string("Access-Control-Allow-Origin", "http://localhost:3000"));
        // 같은 주소의 HEAD(있는지만 묻기)도 GET처럼 연다. 막으면 개발 중 브라우저에서 부른 HEAD가 403이 된다
        mockMvc.perform(head("/api/players/1").header("Origin", "http://localhost:3000"))
                .andExpect(status().isOk())
                .andExpect(header().string("Access-Control-Allow-Origin", "http://localhost:3000"));
        mockMvc.perform(get("/api/players").header("Origin", "http://evil.example"))
                .andExpect(status().isForbidden());
    }
}
