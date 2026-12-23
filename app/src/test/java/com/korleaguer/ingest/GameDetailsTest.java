package com.korleaguer.ingest;

import com.korleaguer.client.MlbGameContent;
import com.korleaguer.client.MlbPlayByPlay;
import com.korleaguer.domain.GameDetail.GameHighlight;
import com.korleaguer.domain.GameDetail.GamePlay;
import com.korleaguer.domain.PlayTrack;
import com.korleaguer.domain.Role;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.core.io.ClassPathResource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.io.InputStream;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 실제 MLB 응답(src/test/resources/mlb, 2026-11-15 받음, 쓰는 칸만 남김)으로 경기 상세를 만든다.
 * - playbyplay-823898.json: /api/v1/game/823898/playByPlay(2026-09-18 SF@LAD). 이정후 4타석 + 다른 타석 하나
 * - content-823898.json: /api/v1/game/823898/content. 이정후 홈런 영상 + 다른 선수 영상 하나
 * - playbyplay-824410.json: /api/v1/game/824410/playByPlay(2026-07-21). 고우석이 상대한 타자 7명 + 다른 타석 하나
 * - content-824410.json: 같은 경기 영상(고우석이 나온 것은 없음)
 * - playbyplay-823471.json: /api/v1/game/823471/playByPlay(2026-04-30 SF@PHI, 2026-12-23 받음). 이정후 5타석과 그 바로 앞 줄
 *   다섯 개, 그리고 9회말 마지막 줄과 10회초 선두 타자(Heliot Ramos, 2루 주자와 함께 시작) 줄. 공 궤적 좌표·주자·점수까지
 *   남겼다(이슈 #598)
 */
class GameDetailsTest {

    private static final long LEE = 808982;
    private static final long GO = 808970;
    /** playbyplay-823471.json에서 10회초 선두 타자로 나온 샌프란시스코 타자 */
    private static final long RAMOS = 671218;
    private final JsonMapper json = JsonMapper.builder().build();

    @Test
    @DisplayName("이정후의 네 타석을 이닝과 한국어 결과, 공과 타구 값으로 담는다")
    void hitterPlateAppearancesInKorean() throws IOException {
        // when
        List<GamePlay> plays = GameDetails.plays(read("playbyplay-823898.json", MlbPlayByPlay.class), LEE,
                Role.HITTER);

        // then
        assertThat(plays).extracting(GamePlay::inning).containsExactly(2, 3, 6, 9);
        assertThat(plays).extracting(GamePlay::resultKo)
                .containsExactly("홈런", "중견수 뜬공", "우익수 뜬공", "3루수 파울 뜬공");
        GamePlay homer = plays.getFirst();
        assertThat(homer.top()).isTrue();
        assertThat(homer.eventType()).isEqualTo("home_run");
        assertThat(homer.rbi()).isEqualTo(1);
        assertThat(homer.opponentName()).isEqualTo("Tyler Glasnow");
        assertThat(homer.balls()).isEqualTo(2);
        assertThat(homer.strikes()).isEqualTo(2);
        assertThat(homer.pitches()).isEqualTo(5);
        assertThat(homer.pitchKo()).isEqualTo("너클 커브");
        assertThat(homer.pitchKmh()).isEqualTo(131); // 81.5 mph
        assertThat(homer.exitKmh()).isEqualTo(157); // 97.7 mph
        assertThat(homer.launchAngle()).isEqualTo(33);
        assertThat(homer.distanceM()).isEqualTo(115); // 377 ft
        // 공 번호 모양(video.PlayVideoFinder.PLAY_ID가 받는 모양과 같다)
        assertThat(homer.playId()).matches("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}");
        assertThat(plays.getLast().opponentName()).isEqualTo("Edwin Díaz");
    }

    @Test
    @DisplayName("아직 끝나지 않은 타석은 결과가 적혀 있어도 경기 상세에 담지 않는다")
    void unfinishedPlateAppearanceIsLeftOut() {
        // given
        // 1회 끝난 안타, 이닝·끝남 여부가 빠진 볼넷(끝난 것으로 본다), 6회 진행 중인 타석
        MlbPlayByPlay pbp = new MlbPlayByPlay(List.of(
                play(new MlbPlayByPlay.About(0, "top", 1, true), "single"),
                play(null, "walk"),
                play(new MlbPlayByPlay.About(40, "top", 6, false), "strikeout")));

        // when
        List<GamePlay> plays = GameDetails.plays(pbp, LEE, Role.HITTER);

        // then
        assertThat(plays).extracting(GamePlay::eventType).containsExactly("single", "walk");
    }

    @Test
    @DisplayName("고우석이 7회말 상대한 타자 일곱 명의 결과를 순서대로 담는다")
    void pitcherSeesEachBatterFaced() throws IOException {
        // when
        List<GamePlay> plays = GameDetails.plays(read("playbyplay-824410.json", MlbPlayByPlay.class), GO,
                Role.PITCHER);

        // then
        assertThat(plays).extracting(GamePlay::resultKo)
                .containsExactly("홈런", "2루타", "2루타", "헛스윙 삼진", "2루타", "루킹 삼진", "중견수 뜬공");
        assertThat(plays.getFirst().opponentName()).isEqualTo("Patrick Bailey");
        assertThat(plays.get(4).rbi()).isEqualTo(2);
        assertThat(plays).allMatch(p -> p.inning() == 7 && !p.top());
    }

    @Test
    @DisplayName("그 선수가 나온 영상만 담고 나온 영상이 없으면 비운다")
    void onlyThePlayersHighlightsWithMp4FirstChoice() throws IOException {
        // when
        List<GameHighlight> highlights = GameDetails.highlights(read("content-823898.json", MlbGameContent.class),
                LEE);

        // then
        assertThat(highlights).hasSize(1);
        GameHighlight homer = highlights.getFirst();
        assertThat(homer.title()).isEqualTo("Jung Hoo Lee's solo home run (10)");
        assertThat(homer.durationSec()).isEqualTo(30);
        assertThat(homer.mp4Url()).startsWith("https://mlb-cuts-diamond.mlb.com/").contains("1280x720").endsWith(".mp4");
        assertThat(homer.hlsUrl()).endsWith(".m3u8");
        assertThat(homer.imageUrl()).contains("w_960");

        // when // then
        assertThat(GameDetails.highlights(read("content-824410.json", MlbGameContent.class), GO)).isEmpty();
        assertThat(GameDetails.highlights(null, LEE)).isEmpty();
    }

    @Test
    @DisplayName("타석 결과를 우전 안타·병살타 같은 말로 옮기고 모르는 것은 영어로 둔다")
    void resultWordsForOtherOutcomes() {
        // when // then
        assertThat(ko("single", null, hit("line_drive", "9"), null)).isEqualTo("우전 안타");
        assertThat(ko("single", null, hit("ground_ball", "6"), null)).isEqualTo("내야 안타");
        assertThat(ko("field_out", "Some batter grounds out, shortstop to first.", hit("ground_ball", "6"), "SS"))
                .isEqualTo("유격수 땅볼");
        assertThat(ko("field_out", "Some batter lines out to second baseman.", hit("line_drive", "4"), "2B"))
                .isEqualTo("2루수 직선타");
        assertThat(ko("grounded_into_double_play", "", hit("ground_ball", "4"), "2B")).isEqualTo("2루수 병살타");
        assertThat(ko("walk", "", null, null)).isEqualTo("볼넷");
        assertThat(ko("hit_by_pitch", "", null, null)).isEqualTo("몸에 맞는 공");
        assertThat(ko("sac_fly", "", hit("fly_ball", "8"), "CF")).isEqualTo("희생 플라이");
        assertThat(ko("field_error", "", hit("ground_ball", "5"), "3B")).isEqualTo("3루수 실책 출루");
        assertThat(ko("something_new", "", null, null)).isEqualTo("Something New");
    }

    @Test
    @DisplayName("이정후의 타석마다 들어온 공을 순서대로 담고 그 타석 마지막 공 번호로 찾는다")
    void everyPitchOfEachPlateAppearanceKeyedByItsLastPitch() throws IOException {
        // given
        MlbPlayByPlay pbp = read("playbyplay-823471.json", MlbPlayByPlay.class);

        // when
        Map<String, PlayTrack> tracks = GameDetails.tracks(pbp, LEE, Role.HITTER);

        // then
        // 열쇠는 경기 상세 타석의 공 번호와 같고 순서도 같다(화면용 API가 이 번호로 타석에 붙인다)
        assertThat(tracks.keySet()).containsExactlyElementsOf(
                GameDetails.plays(pbp, LEE, Role.HITTER).stream().map(GamePlay::playId).toList());
        assertThat(tracks.values()).extracting(t -> t.pitches().size()).containsExactly(4, 3, 5, 6, 1);
        // 2회 우전 안타: 왼손 투수의 싱커 둘을 지켜보고 볼 하나를 고른 뒤 슬라이더를 쳤다
        PlayTrack single = tracks.values().iterator().next();
        assertThat(single.batSide()).isEqualTo("L");
        assertThat(single.pitchHand()).isEqualTo("L");
        assertThat(single.pitches()).extracting(PlayTrack.Pitch::call)
                .containsExactly("CALLED_STRIKE", "CALLED_STRIKE", "BALL", "IN_PLAY");
        assertThat(single.pitches()).extracting(PlayTrack.Pitch::callKo)
                .containsExactly("스트라이크", "스트라이크", "볼", "타격");
        assertThat(single.pitches()).extracting(PlayTrack.Pitch::pitchKo)
                .containsExactly("싱커", "싱커", "싱커", "슬라이더");
        assertThat(single.pitches()).extracting(PlayTrack.Pitch::pitchKmh).containsExactly(151, 154, 153, 140);
        assertThat(single.pitches()).extracting(p -> p.balls() + "-" + p.strikes())
                .containsExactly("0-1", "0-2", "1-2", "1-2");
    }

    @Test
    @DisplayName("타석을 시작할 때의 주자·아웃·점수는 바로 앞 타석이 끝났을 때의 것이다")
    void situationAtTheStartComesFromThePlayBefore() throws IOException {
        // when
        List<PlayTrack> tracks = List.copyOf(
                GameDetails.tracks(read("playbyplay-823471.json", MlbPlayByPlay.class), LEE, Role.HITTER).values());

        // then
        // 2회 1사 1루(앞 타자 안타), 0:2로 뒤진 채 들어서 안타를 쳤다. 점수와 아웃은 그대로다
        PlayTrack second = tracks.get(0);
        assertThat(List.of(second.onFirst(), second.onSecond(), second.onThird())).containsExactly(true, false, false);
        assertThat(List.of(second.outsBefore(), second.outsAfter())).containsExactly(1, 1);
        assertThat(List.of(second.awayScoreBefore(), second.homeScoreBefore(), second.awayScoreAfter(),
                second.homeScoreAfter())).containsExactly(0, 2, 0, 2);
        // 7회 2사 주자 없이 들어서 뜬공으로 이닝이 끝났다
        PlayTrack seventh = tracks.get(3);
        assertThat(List.of(seventh.onFirst(), seventh.onSecond(), seventh.onThird()))
                .containsExactly(false, false, false);
        assertThat(List.of(seventh.outsBefore(), seventh.outsAfter())).containsExactly(2, 3);
        // 9회 2사 1·3루, 4:4에서 적시타로 5:4를 만들었다
        PlayTrack ninth = tracks.get(4);
        assertThat(List.of(ninth.onFirst(), ninth.onSecond(), ninth.onThird())).containsExactly(true, false, true);
        assertThat(List.of(ninth.outsBefore(), ninth.outsAfter())).containsExactly(2, 2);
        assertThat(List.of(ninth.awayScoreBefore(), ninth.homeScoreBefore(), ninth.awayScoreAfter(),
                ninth.homeScoreAfter())).containsExactly(4, 4, 5, 4);
    }

    @Test
    @DisplayName("타석이 끝난 뒤 주자는 MLB가 그 타석에 적어 준 주자이고, 이닝이 끝났으면 비어 있다")
    void runnersAfterComeFromThePlayItselfAndAreEmptyOnceTheInningEnds() throws IOException {
        // when
        List<PlayTrack> tracks = List.copyOf(
                GameDetails.tracks(read("playbyplay-823471.json", MlbPlayByPlay.class), LEE, Role.HITTER).values());

        // then
        // 2회 1사 1루에서 우전 안타: 1루 주자가 3루까지 가서 1·3루가 됐다
        assertThat(tracks.get(0).runnersAfter()).isEqualTo(new PlayTrack.Runners(true, false, true));
        // 6회 선두 타자 볼넷: 1루
        assertThat(tracks.get(2).runnersAfter()).isEqualTo(new PlayTrack.Runners(true, false, false));
        // 7회 2사에서 뜬공으로 이닝이 끝났다
        assertThat(tracks.get(3).runnersAfter()).isEqualTo(new PlayTrack.Runners(false, false, false));
        // 9회 2사 1·3루에서 적시타: 3루 주자가 들어오고 1·2루가 됐다
        assertThat(tracks.get(4).runnersAfter()).isEqualTo(new PlayTrack.Runners(true, true, false));
    }

    @Test
    @DisplayName("3아웃으로 이닝이 끝난 타석은 MLB가 주자를 적어 줘도 타석 뒤 주자를 비운다")
    void runnersAfterAreEmptyOnTheThirdOutEvenIfMlbListsOne() throws IOException {
        // given
        // 7회 2사에서 뜬공으로 이닝이 끝난 타석에, 실제 응답에는 없는 타석 뒤 1루 주자를 적어 넣는다
        JsonNode pbp;
        try (InputStream in = new ClassPathResource("mlb/playbyplay-823471.json").getInputStream()) {
            pbp = json.readTree(in);
        }
        JsonNode third = null;
        for (JsonNode play : pbp.get("allPlays")) {
            if (play.get("matchup").get("batter").get("id").asLong() == LEE && play.get("count").get("outs").asInt() == 3) {
                third = play;
            }
        }
        assertThat(third).as("이정후가 3아웃을 당한 타석").isNotNull();
        ((ObjectNode) third.get("matchup")).putObject("postOnFirst").put("id", 1L).put("fullName", "Somebody");

        // when
        List<PlayTrack> tracks = List.copyOf(
                GameDetails.tracks(json.treeToValue(pbp, MlbPlayByPlay.class), LEE, Role.HITTER).values());

        // then
        assertThat(tracks.get(3).outsAfter()).isEqualTo(3);
        assertThat(tracks.get(3).runnersAfter()).isEqualTo(new PlayTrack.Runners(false, false, false));
    }

    @Test
    @DisplayName("이닝 첫 타자는 앞 이닝의 주자와 아웃을 물려받지 않고 점수만 이어받는다")
    void leadoffBatterStartsWithNoRunnersAndNoOuts() throws IOException {
        // when
        // 4회초 선두 타자. 바로 앞 줄은 3회말을 끝낸 병살타(3아웃, 0:2)다
        PlayTrack fourth = List.copyOf(
                GameDetails.tracks(read("playbyplay-823471.json", MlbPlayByPlay.class), LEE, Role.HITTER).values())
                .get(1);

        // then
        assertThat(List.of(fourth.onFirst(), fourth.onSecond(), fourth.onThird()))
                .containsExactly(false, false, false);
        assertThat(List.of(fourth.outsBefore(), fourth.outsAfter())).containsExactly(0, 1);
        assertThat(List.of(fourth.awayScoreBefore(), fourth.homeScoreBefore())).containsExactly(0, 2);
    }

    @Test
    @DisplayName("연장 이닝 첫 타자는 MLB가 2루에 세운 주자와 함께 시작한다")
    void extraInningLeadoffStartsWithThePlacedRunnerOnSecond() throws IOException {
        // when
        // 10회초 선두 타자 Heliot Ramos. 바로 앞 줄은 9회말을 끝낸 뜬공(3아웃, 5:5)이고,
        // MLB는 이 타석에 'Drew Gilbert starts inning at 2nd base' 동작을 적어 준다
        PlayTrack tenth = List.copyOf(
                GameDetails.tracks(read("playbyplay-823471.json", MlbPlayByPlay.class), RAMOS, Role.HITTER).values())
                .getFirst();

        // then
        assertThat(List.of(tenth.onFirst(), tenth.onSecond(), tenth.onThird())).containsExactly(false, true, false);
        assertThat(List.of(tenth.outsBefore(), tenth.outsAfter())).containsExactly(0, 0);
        assertThat(List.of(tenth.awayScoreBefore(), tenth.homeScoreBefore())).containsExactly(5, 5);
    }

    @Test
    @DisplayName("공 궤적은 MLB 좌표를 소수 셋째 자리까지, 타구가 간 곳은 홈플레이트에서 잰 피트로 담는다")
    void flightKeepsMlbCoordinatesAndHitSpotIsInFeetFromHome() throws IOException {
        // when
        List<PlayTrack> tracks = List.copyOf(
                GameDetails.tracks(read("playbyplay-823471.json", MlbPlayByPlay.class), LEE, Role.HITTER).values());

        // then
        // 2회 안타가 된 슬라이더(MLB 값: x0 1.4725…, vY0 -127.0524…, plateTime 0.4327…, extension 6.9810…)
        assertThat(tracks.get(0).pitches().getLast().flight()).isEqualTo(new PlayTrack.Flight(
                1.473, 50.003, 6.188, -4.667, -127.052, -4.534, 0.409, 28.473, -33.497, 0.433, 6.981, 3.224, 1.627));
        // MLB 구장 그림의 점 (183.3, 111.46) → 홈플레이트에서 오른쪽 144.7피트, 중견수 쪽 217.0피트(우익수 앞)
        assertThat(tracks.get(0).hitSpot()).isEqualTo(new PlayTrack.HitSpot(144.7, 217.0));
        // 6회 볼넷은 친 공이 없다
        assertThat(tracks.get(2).hitSpot()).isNull();
    }

    @ParameterizedTest(name = "MLB 코드 {0} → {1} {2}")
    @DisplayName("공 판정 코드를 볼·스트라이크·헛스윙·파울·타격으로 묶고 한국 중계 말로 옮긴다")
    @CsvSource({
            "B, BALL, 볼", "*B, BALL, 볼", "H, HIT_BY_PITCH, 몸에 맞는 공",
            "C, CALLED_STRIKE, 스트라이크",
            "S, SWINGING_STRIKE, 헛스윙", "W, SWINGING_STRIKE, 헛스윙", "M, SWINGING_STRIKE, 번트 헛스윙",
            "F, FOUL, 파울", "T, FOUL, 파울팁", "L, FOUL, 번트 파울",
            "X, IN_PLAY, 타격", "D, IN_PLAY, 타격", "E, IN_PLAY, 타격"})
    void pitchCallKinds(String code, String call, String callKo) {
        // when
        PlayTrack.Pitch pitch = onlyPitch(pitched(details(code, "MLB words", null, null),
                null));

        // then
        assertThat(pitch.call()).isEqualTo(call);
        assertThat(pitch.callKo()).isEqualTo(callKo);
    }

    @Test
    @DisplayName("처음 보는 공 판정 코드는 MLB의 인플레이·스트라이크 표시로 가르고 영어 설명을 그대로 둔다")
    void unknownPitchCodeFallsBackToMlbFlags() {
        // when // then
        assertThat(onlyPitch(pitched(details("??", "New In Play", true, false), null)))
                .extracting(PlayTrack.Pitch::call, PlayTrack.Pitch::callKo).containsExactly("IN_PLAY", "New In Play");
        assertThat(onlyPitch(pitched(details("??", "New Strike", false, true), null)))
                .extracting(PlayTrack.Pitch::call, PlayTrack.Pitch::callKo)
                .containsExactly("CALLED_STRIKE", "New Strike");
        assertThat(onlyPitch(pitched(details("??", null, false, false), null)))
                .extracting(PlayTrack.Pitch::call, PlayTrack.Pitch::callKo).containsExactly("BALL", "볼");
    }

    @Test
    @DisplayName("추적 장비가 없어 좌표가 빠진 공은 궤적 없이 담고, 공을 놓은 거리만 빠졌으면 궤적을 담는다")
    void flightNeedsEveryCoordinateButNotExtension() {
        // given
        MlbPlayByPlay.Details ball = details("B", "Ball", false, false);
        MlbPlayByPlay.PitchCoordinates noDrop = new MlbPlayByPlay.PitchCoordinates(1.0, 50.0, 6.0, -4.0, -127.0, -4.5,
                0.4, 28.0, null);

        // when // then
        // 마이너 구장: 구속만 온다
        assertThat(onlyPitch(pitched(ball, new MlbPlayByPlay.PitchData(90.0, null, null, null, null, null)))
                .flight()).isNull();
        // 좌표 아홉 개 중 하나(aZ)가 빠졌다
        assertThat(onlyPitch(pitched(ball, new MlbPlayByPlay.PitchData(90.0, 3.2, 1.6, noDrop, 0.43, 6.5))).flight())
                .isNull();
        // 걸린 시간이 빠졌다
        assertThat(onlyPitch(pitched(ball, new MlbPlayByPlay.PitchData(90.0, 3.2, 1.6, coordinates(), null, 6.5)))
                .flight()).isNull();
        // 공을 놓은 거리(extension)만 빠졌다
        assertThat(onlyPitch(pitched(ball, new MlbPlayByPlay.PitchData(90.0, 3.2, 1.6, coordinates(), 0.43, null)))
                .flight()).isEqualTo(
                        new PlayTrack.Flight(1.0, 50.0, 6.0, -4.0, -127.0, -4.5, 0.4, 28.0, -33.0, 0.43, null, 3.2, 1.6));
    }

    @Test
    @DisplayName("공 없이 끝난 타석은 공 기록을 만들지 않는다")
    void plateAppearanceWithoutAPitchHasNoTrack() {
        // given
        // 공 없이 준 고의4구
        MlbPlayByPlay pbp = new MlbPlayByPlay(List.of(play(new MlbPlayByPlay.About(0, "top", 1, true), "intent_walk")));

        // when // then
        assertThat(GameDetails.plays(pbp, LEE, Role.HITTER)).hasSize(1);
        assertThat(GameDetails.tracks(pbp, LEE, Role.HITTER)).isEmpty();
    }

    @Test
    @DisplayName("영상 길이를 초로 바꾸고 읽을 수 없으면 비운다")
    void durationSeconds() {
        // when // then
        assertThat(GameDetails.seconds("00:00:30")).isEqualTo(30);
        assertThat(GameDetails.seconds("00:01:05")).isEqualTo(65);
        assertThat(GameDetails.seconds("bad")).isNull();
        assertThat(GameDetails.seconds(null)).isNull();
    }

    /** 이정후 타석 하나(공 정보 없음) */
    private static MlbPlayByPlay.Play play(MlbPlayByPlay.About about, String eventType) {
        return new MlbPlayByPlay.Play(new MlbPlayByPlay.Result(null, eventType, "", 0, null, null), about, null,
                matchup(), List.of(), List.of());
    }

    private static MlbPlayByPlay.Matchup matchup() {
        return new MlbPlayByPlay.Matchup(new MlbPlayByPlay.Person(LEE, "Jung Hoo Lee"),
                new MlbPlayByPlay.Person(1L, "Some Pitcher"), null, null, null, null, null);
    }

    /** 이정후가 공 하나로 끝낸 타석. 그 공의 판정·궤적만 정한다 */
    private static MlbPlayByPlay pitched(MlbPlayByPlay.Details details, MlbPlayByPlay.PitchData data) {
        MlbPlayByPlay.Event pitch = new MlbPlayByPlay.Event(true, "pitch-1", details,
                new MlbPlayByPlay.Count(0, 0, 0), data, null);
        return new MlbPlayByPlay(List.of(new MlbPlayByPlay.Play(
                new MlbPlayByPlay.Result(null, "single", "", 0, null, null), null, null, matchup(), List.of(pitch),
                List.of())));
    }

    private static MlbPlayByPlay.Details details(String code, String description, Boolean inPlay, Boolean strike) {
        return new MlbPlayByPlay.Details(code, description, null, inPlay, strike, null);
    }

    private static MlbPlayByPlay.PitchCoordinates coordinates() {
        return new MlbPlayByPlay.PitchCoordinates(1.0, 50.0, 6.0, -4.0, -127.0, -4.5, 0.4, 28.0, -33.0);
    }

    private static MlbPlayByPlay.HitData hit(String trajectory, String location) {
        return new MlbPlayByPlay.HitData(90.0, 10.0, 200.0, trajectory, location, null);
    }

    private static String ko(String eventType, String description, MlbPlayByPlay.HitData hit, String fielder) {
        MlbPlayByPlay.Event last = new MlbPlayByPlay.Event(true, "x",
                details("X", null, null, null), null, null, hit);
        List<MlbPlayByPlay.Runner> runners = fielder == null ? List.of() : List.of(new MlbPlayByPlay.Runner(null,
                List.of(new MlbPlayByPlay.Credit(new MlbPlayByPlay.Position(fielder), "f_assist"))));
        String event = "something_new".equals(eventType) ? "Something New" : null;
        MlbPlayByPlay.Play play = new MlbPlayByPlay.Play(
                new MlbPlayByPlay.Result(event, eventType, description, 0, null, null), null, null, null, List.of(last),
                runners);
        return GameDetails.resultKo(play, last);
    }

    private static PlayTrack.Pitch onlyPitch(MlbPlayByPlay pbp) {
        return GameDetails.tracks(pbp, LEE, Role.HITTER).get("pitch-1").pitches().getFirst();
    }

    private <T> T read(String name, Class<T> type) throws IOException {
        try (InputStream in = new ClassPathResource("mlb/" + name).getInputStream()) {
            return json.readValue(in, type);
        }
    }
}
