package com.korleaguer.ingest;

import com.korleaguer.config.DataMode;
import com.korleaguer.config.KorleaguerProperties;
import com.korleaguer.config.RosterProperties;
import com.korleaguer.domain.Photo;
import com.korleaguer.domain.PhotoRepository;
import com.korleaguer.news.HttpGetter;
import com.korleaguer.news.PoliteFetcher;
import com.korleaguer.photo.PhotoSources;
import com.korleaguer.posting.PostingProperties;
import com.korleaguer.posting.Postings;
import com.korleaguer.support.CommittedDbTest;
import com.korleaguer.support.Hashes;
import com.korleaguer.support.MutableClock;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 사진 호스팅: 주기 작업만 받고(화면 요청은 저장본만 읽음), 처음 한 번만 받고, 7일마다 바뀌었는지만 묻고(같으면 다시 쓰지 않음),
 * 목록에 없는 사진은 받지 않는다. 받기에 실패해도 저장본은 지키고, 빠진 사진은 다음 주기에 다시 받는다.
 * 사진은 실제 DB에 저장하고 DB에서 다시 읽어 본다(저장을 되돌리지 않는다). 사진 사이트만 가짜다.
 * 사진 표는 앞뒤로 통째로 비운다. 주기 작업이 목록에 없는 사진 줄을 모두 지우므로 이 클래스가 표 전체를 쓰고,
 * 테스트 설정은 사진 받기를 꺼 두어 다른 테스트가 사진 줄을 만들지 않는다.
 */
@CommittedDbTest
class PhotoStoreTest {

    private static final String MLB = "https://img.example.com/people/808982/headshot";
    /** 확인값(ETag·Last-Modified)을 주지 않는 사진 */
    private static final String MLB_NO_VALIDATORS = "https://img.example.com/people/808975/headshot";
    /** 그림 말고는 다 막는(robots.txt 403) 사진 서버의 KBO 시즌 사진 */
    private static final String KBO = "https://img.example.kr/2023/67341.jpg";

    private final MutableClock clock = new MutableClock(Instant.parse("2026-11-11T01:00:00Z"));
    private final Map<String, Deque<HttpGetter.Reply>> replies = new HashMap<>();
    private final List<String> requested = new ArrayList<>();
    private final List<Map<String, String>> sentHeaders = new ArrayList<>();
    private PhotoSources lastSources;

    @Autowired
    private PhotoRepository repository;

    @BeforeEach
    void setUp() {
        repository.deleteAll();
        reply("https://img.example.com/robots.txt", 404, "", Map.of());
        reply("https://img.example.kr/robots.txt", 403, "", Map.of()); // 그림 말고는 다 막는 사진 서버
    }

    @AfterEach
    void tearDown() {
        repository.deleteAll();
    }

    @Test
    @DisplayName("사진은 원본에서 한 번만 받고 그 뒤에는 저장해 둔 것을 준다")
    void refreshFetchesOnceThenRequestsServeTheStoredCopy() {
        // given
        reply(MLB, 200, "face", Map.of("content-type", "image/webp", "etag", "\"v1\""));
        PhotoStore store = store(DataMode.MLB);

        // when
        store.refresh();
        Optional<Photo> first = store.load("mlb-808982");
        Optional<Photo> second = store.load("mlb-808982");
        store.refresh(); // 이미 받았고 7일이 안 지났다: 원본을 부르지 않는다

        // then
        assertThat(first).map(Photo::getContentType).contains("image/webp");
        assertThat(second).map(p -> new String(p.getData(), StandardCharsets.UTF_8)).contains("face");
        assertThat(requested.stream().filter(MLB::equals)).hasSize(1);
        assertThat(sentHeaders.get(requested.indexOf(MLB))).containsKey("Accept");
    }

    @Test
    @DisplayName("robots.txt 요청을 403으로 거절한 사진 서버에서도 골라 둔 선수 사진은 받는다")
    void robotsForbiddenImageServerStillServesTheChosenPhoto() {
        // given
        reply(KBO, 200, "heroes", Map.of("content-type", "image/jpeg"));
        PhotoStore store = storeWithPostingSeasonPhoto("https://img.example.kr/{season}/{kboId}.jpg");

        // when
        store.refresh();

        // then
        assertThat(store.load("kbo-67341-2023")).isPresent();
    }

    @Test
    @DisplayName("사진이 아직 없어도 화면 요청은 원본을 부르지 않는다")
    void requestsNeverCallTheSourceEvenWhenThePhotoIsMissing() {
        // given
        reply(MLB, 200, "face", Map.of("content-type", "image/webp"));
        PhotoStore store = store(DataMode.MLB);

        // when // then
        assertThat(store.load("mlb-808982")).isEmpty(); // 아직 받지 않았다: 화면은 이름 첫 글자 원
        assertThat(requested).isEmpty(); // 화면 요청은 DB만 읽는다
        assertThat(repository.count()).isZero();
    }

    @Test
    @DisplayName("사진 주소가 바뀌면 새 사진을 받을 때까지 옛 사진을 준다")
    void changedSourceKeepsServingTheOldCopyUntilRefreshFetchesTheNewOne() {
        // given
        Photo row = new Photo("mlb-808982");
        row.replace("https://img.example.com/old/808982", "image/webp", "old".getBytes(StandardCharsets.UTF_8),
                Hashes.sha256("old".getBytes(StandardCharsets.UTF_8)), null, null, clock.instant());
        repository.save(row);
        reply(MLB, 200, "new", Map.of("content-type", "image/webp"));
        PhotoStore store = store(DataMode.MLB);

        // when // then
        assertThat(store.load("mlb-808982")).map(p -> new String(p.getData(), StandardCharsets.UTF_8)).contains("old");
        assertThat(requested).isEmpty();

        // when
        store.refresh();

        // then
        assertThat(store.load("mlb-808982")).map(p -> new String(p.getData(), StandardCharsets.UTF_8)).contains("new");
        assertThat(stored("mlb-808982").getSourceUrl()).isEqualTo(MLB);
    }

    @Test
    @DisplayName("한 선수의 사진이 원본에 없어도 다른 선수 사진은 받는다")
    void oneMissingPhotoAtTheSourceDoesNotStopTheOtherPhotos() {
        // given
        reply(MLB, 404, "", Map.of()); // 이정후 사진 주소만 틀렸다
        reply(MLB_NO_VALIDATORS, 200, "kim", Map.of("content-type", "image/webp"));
        PhotoStore store = store(DataMode.MLB);

        // when // then
        assertThat(store.refresh()).isEqualTo(1); // 같은 사진 서버를 쉬게 하지 않아 김혜성 사진은 받는다
        assertThat(store.load("mlb-808982")).isEmpty();
        assertThat(store.load("mlb-808975")).isPresent();

        // given
        reply(MLB, 200, "face", Map.of("content-type", "image/webp")); // 주소를 고친 다음 주기
        clock.advance(Duration.ofMinutes(10));

        // when // then
        assertThat(store.refresh()).isEqualTo(1);
        assertThat(store.load("mlb-808982")).isPresent();
    }

    @Test
    @DisplayName("사진 받기에 실패하면 저장된 사진을 지키고 나중에 빠진 사진을 받는다")
    void failedFetchKeepsTheStoredCopyAndALaterRunFillsTheMissingPhoto() {
        // given
        Photo row = new Photo("mlb-808975");
        row.replace("https://img.example.com/old/808975", "image/webp", "kim".getBytes(StandardCharsets.UTF_8),
                Hashes.sha256("kim".getBytes(StandardCharsets.UTF_8)), null, null, clock.instant());
        repository.save(row);
        reply(MLB, 500, "", Map.of());
        reply(MLB_NO_VALIDATORS, 500, "", Map.of());
        PhotoStore store = store(DataMode.MLB);

        // when // then
        assertThat(store.refresh()).isZero(); // 원본이 실패: 이정후는 아직 없고, 김혜성은 옛 저장본을 지킨다
        assertThat(store.load("mlb-808982")).isEmpty();
        assertThat(store.load("mlb-808975")).map(p -> new String(p.getData(), StandardCharsets.UTF_8)).contains("kim");

        // given
        reply(MLB, 200, "face", Map.of("content-type", "image/webp"));
        reply(MLB_NO_VALIDATORS, 200, "kim2", Map.of("content-type", "image/webp"));
        clock.advance(Duration.ofMinutes(10));

        // when
        store.refresh(); // 실패한 사이트는 아직 쉬는 중: 원본을 부르지 않는다

        // then
        assertThat(store.load("mlb-808982")).isEmpty();

        // given
        clock.advance(Duration.ofMinutes(30));

        // when // then
        assertThat(store.refresh()).isEqualTo(2); // 쉬는 시간이 지난 다음 주기에 빠진 사진과 바뀐 주소의 사진을 받는다
        assertThat(store.load("mlb-808982")).map(p -> new String(p.getData(), StandardCharsets.UTF_8)).contains("face");
        assertThat(store.load("mlb-808975")).map(p -> new String(p.getData(), StandardCharsets.UTF_8)).contains("kim2");
    }

    @Test
    @DisplayName("목록에 없는 사진을 달라고 하면 원본을 부르지 않고 빈 결과를 준다")
    void unknownKeysAreNeverFetched() {
        // when // then
        assertThat(store(DataMode.MLB).load("mlb-1")).isEmpty();
        assertThat(requested).isEmpty();
    }

    @Test
    @DisplayName("샘플 모드에서는 사진을 받지 않는다")
    void sampleModeNeverFetches() {
        // given
        reply(MLB, 200, "face", Map.of("content-type", "image/webp"));
        PhotoStore store = store(DataMode.SAMPLE);

        // when // then
        assertThat(store.load("mlb-808982")).isEmpty();
        assertThat(store.refresh()).isZero();
        assertThat(requested).isEmpty();
    }

    @Test
    @DisplayName("7일이 지나면 바뀌었는지만 묻고 같은 사진이면 다시 쓰지 않는다")
    void recheckAfterSevenDaysUsesConditionalHeadersAndKeepsTheCopyWhenUnchanged() {
        // given
        reply(MLB, 200, "face", Map.of("content-type", "image/webp", "etag", "\"v1\"",
                "last-modified", "Wed, 11 Nov 2026 01:00:00 GMT"));
        reply(MLB_NO_VALIDATORS, 200, "kim", Map.of("content-type", "image/webp"));
        PhotoStore store = store(DataMode.MLB);

        // when // then
        assertThat(store.refresh()).isEqualTo(2);

        // given
        int before = requested.size();
        Instant kimFetched = stored("mlb-808975").getFetchedAt();

        clock.advance(Duration.ofDays(3));

        // when // then
        assertThat(store.refresh()).isZero();
        assertThat(requested).hasSize(before); // 7일 전에는 묻지도 않는다

        // given
        reply(MLB, 304, "", Map.of());
        reply(MLB_NO_VALIDATORS, 200, "kim", Map.of("content-type", "image/webp")); // 확인값이 없는 서버: 받아도 같으면 다시 쓰지 않는다
        clock.advance(Duration.ofDays(5));
        Instant askedFrom = clock.instant();

        // when // then
        assertThat(store.refresh()).isZero();

        int mlbAsk = requested.lastIndexOf(MLB);
        assertThat(sentHeaders.get(mlbAsk))
                .containsEntry("If-None-Match", "\"v1\"")
                .containsEntry("If-Modified-Since", "Wed, 11 Nov 2026 01:00:00 GMT");
        assertThat(stored("mlb-808982").getCheckedAt()).isAfterOrEqualTo(askedFrom); // 물어본 시각으로 바뀜
        assertThat(stored("mlb-808975").getFetchedAt()).isEqualTo(kimFetched); // 같은 사진이라 다시 쓰지 않음
    }

    @Test
    @DisplayName("원본 사진이 바뀌면 저장해 둔 사진도 새것으로 바뀐다")
    void changedPhotoReplacesTheCopy() {
        // given
        reply(MLB, 200, "old", Map.of("content-type", "image/webp", "etag", "\"v1\""));
        PhotoStore store = store(DataMode.MLB);
        store.refresh();

        reply(MLB, 200, "new", Map.of("content-type", "image/webp", "etag", "\"v2\""));
        clock.advance(Duration.ofDays(8));

        // when
        store.refresh();

        // then
        assertThat(new String(stored("mlb-808982").getData(), StandardCharsets.UTF_8)).isEqualTo("new");
        assertThat(stored("mlb-808982").getEtag()).isEqualTo("\"v2\"");
    }

    @Test
    @DisplayName("지난 시즌 사진은 한 번 받으면 원본이 바뀌어도 다시 묻지 않는다")
    void seasonPhotoIsFetchedOnceAndNeverAskedAgain() {
        // given
        String past = "https://kbo.example/2023/67341.jpg";
        reply("https://kbo.example/robots.txt", 404, "", Map.of());
        reply(past, 200, "heroes", Map.of("content-type", "image/jpeg"));
        PhotoStore store = storeWithPostingSeasonPhoto("https://kbo.example/{season}/{kboId}.jpg");
        store.refresh();
        assertThat(store.load("kbo-67341-2023")).isPresent();
        int before = requested.size();

        // 원본이 다른 팀 사진으로 바뀌어도, 7일이 아니라 한 해가 지나도 다시 묻지 않는다
        reply(past, 200, "giants", Map.of("content-type", "image/jpeg"));
        clock.advance(Duration.ofDays(400));

        // when
        store.refresh();

        // then
        assertThat(requested.stream().skip(before).filter(past::equals)).isEmpty();
        assertThat(new String(stored("kbo-67341-2023").getData(), StandardCharsets.UTF_8)).isEqualTo("heroes");
        assertThat(PhotoSources.seasonFixed("kbo-67341-2023")).isTrue();
        assertThat(PhotoSources.seasonFixed("mlb-808982")).isFalse();
        assertThat(PhotoSources.seasonFixed("kbo-si-hwan-roh-2026")).isFalse(); // 포스팅 선수 편집본(우리 파일)
    }

    @Test
    @DisplayName("포스팅 선수 사진은 우리 편집본을 주고 원본은 받지 않는다")
    void postingPlayerPhotoIsOurEditedFileUnderTheSeasonName() throws Exception {
        // given
        String original = "https://img.example.kr/player/69737.png";
        reply(original, 200, "naver", Map.of("content-type", "image/png"));
        byte[] edited;
        try (var in = getClass().getClassLoader().getResourceAsStream("photos/kbo-si-hwan-roh-2026.jpg")) {
            edited = in.readAllBytes();
        }

        // when // then
        for (DataMode mode : List.of(DataMode.MLB, DataMode.SAMPLE)) { // 우리 파일이라 샘플 모드에서도 준다
            PhotoStore store = storeWithPostingPlayer(original, mode);
            Optional<Photo> photo = store.load("kbo-si-hwan-roh-2026");

            assertThat(photo).map(Photo::getContentType).contains("image/jpeg");
            assertThat(photo).map(Photo::getData).contains(edited);
            // 옛 이름(KBO 사진 서버 원본 94×118을 받아 두던 kbo-si-hwan-roh)은 더 주지 않는다
            assertThat(store.load("kbo-si-hwan-roh")).isEmpty();
            assertThat(store.refresh()).isZero();
        }
        assertThat(requested).isEmpty(); // 원본(photo-url)은 출처 기록이라 받지 않는다
        assertThat(repository.count()).isZero(); // 앱에 들어 있는 파일이라 DB에 두지 않는다
    }

    @Test
    @DisplayName("지난 포스팅 선수 사진은 우리 편집본을 주고 원본은 받지 않는다")
    void pastPostingPhotoIsOurEditedFileAndNeverFetched() throws Exception {
        // given
        String original = "https://archive.example/web/2024/673490.jpg";
        reply(original, 200, "padres", Map.of("content-type", "image/jpeg"));
        byte[] edited;
        try (var in = getClass().getClassLoader().getResourceAsStream("photos/posting-673490-2024.jpg")) {
            edited = in.readAllBytes();
        }

        // when // then
        for (DataMode mode : List.of(DataMode.MLB, DataMode.SAMPLE)) { // 우리 파일이라 샘플 모드에서도 준다
            PhotoStore store = storeWithPastPhoto(original, mode);
            Optional<Photo> photo = store.load("posting-673490-2024");

            assertThat(photo).map(Photo::getContentType).contains("image/jpeg");
            assertThat(photo).map(Photo::getData).contains(edited);
            assertThat(photo).map(Photo::getSha256).contains(Hashes.sha256(edited));
            assertThat(store.refresh()).isZero();
        }
        assertThat(store(DataMode.MLB).load("mlb-673490-2024")).isEmpty(); // 원본은 더 받지 않는다
        assertThat(requested).isEmpty();
        assertThat(repository.count()).isZero(); // 앱에 들어 있는 파일이라 DB에 두지 않는다
    }

    @Test
    @DisplayName("과거 소속팀 사진은 우리 편집본을 주고 KBO 원본은 받지 않는다")
    void pastTeamPhotoIsOurEditedPngAndNeverFetched() throws Exception {
        // given
        reply("https://kbo.example/robots.txt", 404, "", Map.of());
        reply("https://kbo.example/2023/67341.jpg", 200, "heroes", Map.of("content-type", "image/jpeg"));
        byte[] edited;
        try (var in = getClass().getClassLoader().getResourceAsStream("photos/career-67341-2023.png")) {
            edited = in.readAllBytes();
        }

        // when // then
        for (DataMode mode : List.of(DataMode.MLB, DataMode.SAMPLE)) { // 우리 파일이라 샘플 모드에서도 준다
            PhotoStore store = storeWithCareerPhoto(mode);
            Optional<Photo> photo = store.load("career-67341-2023");

            assertThat(photo).map(Photo::getContentType).contains("image/png");
            assertThat(photo).map(Photo::getData).contains(edited);
            assertThat(store.load("kbo-67341-2023")).isEmpty(); // KBO 원본(94×118)은 받지 않는다
            assertThat(store.refresh()).isZero();
        }
        assertThat(requested).isEmpty();
        assertThat(repository.count()).isZero(); // 앱에 들어 있는 파일이라 DB에 두지 않는다
    }

    @Test
    @DisplayName("사진을 받으면 주소에 버전이 붙고 사진이 바뀌면 버전도 바뀐다")
    void pathGetsAContentVersionOnceThePhotoIsStoredAndChangesWhenTheContentChanges() {
        // given
        reply(MLB, 200, "face", Map.of("content-type", "image/webp"));
        PhotoStore store = store(DataMode.MLB);

        // when // then
        assertThat(lastSources.mlbPath(808982L)).isEqualTo("/photos/mlb-808982"); // 아직 받지 못했다: 버전 없음

        // when
        store.refresh();

        // then
        String first = lastSources.mlbPath(808982L);
        assertThat(first).isEqualTo("/photos/mlb-808982?v=" + Hashes.sha256("face".getBytes(StandardCharsets.UTF_8)).substring(0, 8));

        // given
        clock.advance(Duration.ofDays(8));
        reply(MLB, 200, "face2", Map.of("content-type", "image/webp"));

        // when // then
        assertThat(store.refresh()).isEqualTo(1);
        assertThat(lastSources.mlbPath(808982L)).isNotEqualTo(first).contains("?v=");
    }

    @Test
    @DisplayName("목록에서 빠진 사진만 지우고 공식 사진을 끄면 아무것도 지우지 않는다")
    void refreshRemovesRowsNotInTheListButKeepsEverythingWhenTheListIsEmpty() {
        // given
        reply(MLB, 200, "face", Map.of("content-type", "image/webp"));
        reply(MLB_NO_VALIDATORS, 200, "kim", Map.of("content-type", "image/webp"));
        PhotoStore store = store(DataMode.MLB);
        store.refresh();
        Photo old = new Photo("kbo-si-hwan-roh");
        old.replace("https://img.example.kr/old.png", "image/png", new byte[]{1}, "ff00ff00ff", null, null, clock.instant());
        repository.save(old);

        // when
        store.refresh();

        // then
        assertThat(repository.findAllKeys()).containsExactlyInAnyOrder("mlb-808982", "mlb-808975"); // 목록에서 빠진 옛 이름 행만 지운다

        // given
        // 공식 사진을 끄면 목록이 비므로 아무것도 지우지 않고, 다시 켜도 받은 사진을 또 받지 않는다
        PhotoStore off = storeWithOfficialPhotos(false);

        // when // then
        assertThat(off.refresh()).isZero();
        assertThat(repository.findAllKeys()).containsExactlyInAnyOrder("mlb-808982", "mlb-808975");

        // given
        int asked = requested.size();

        // when // then
        assertThat(store(DataMode.MLB).refresh()).isZero();
        assertThat(requested).hasSize(asked);
    }

    @Test
    @DisplayName("공식 사진을 켰는데 목록이 비면 저장된 사진을 지우지 않는다")
    void unlistedRowsAreKeptWhenTheSwitchIsOnButTheListCameOutEmpty() {
        // given
        Photo row = new Photo("mlb-808982");
        row.replace(MLB, "image/webp", new byte[]{1}, "abcdef0123456789", null, null, clock.instant());
        repository.save(row);
        PhotoSources empty = new PhotoSources(new RosterProperties(List.of()),
                new Postings(new PostingProperties(List.of(), List.of())),
                new KorleaguerProperties(null, null, null, null, new KorleaguerProperties.Images(true, null, null), null));

        // when // then
        assertThat(empty.listUsable()).isFalse(); // 켰는데 0개: 비정상

        // when
        new PhotoStore(empty, repository, fetcher(), DataMode.MLB, clock).refresh();

        // then
        assertThat(repository.findById("mlb-808982")).isPresent();
    }

    @Test
    @DisplayName("저장해 둔 사진은 새로 받기 전에도 주소에 버전이 붙는다")
    void storedHashesGiveTheAddressAVersionFromTheStart() {
        // given
        Photo row = new Photo("mlb-808982");
        row.replace(MLB, "image/webp", new byte[]{1}, "abcdef0123456789", null, null, clock.instant());
        repository.save(row);
        PhotoStore store = store(DataMode.MLB);

        // when
        store.rememberStoredHashes();

        // then
        assertThat(lastSources.mlbPath(808982L)).isEqualTo("/photos/mlb-808982?v=abcdef01");
        assertThat(lastSources.mlbPath(808975L)).isEqualTo("/photos/mlb-808975"); // 저장본이 없으면 버전 없음
    }

    @Test
    @DisplayName("이미지가 아닌 응답은 저장하지 않는다")
    void notAnImageIsIgnored() {
        // given
        reply(MLB, 200, "<html>blocked</html>", Map.of("content-type", "text/html"));
        PhotoStore store = store(DataMode.MLB);

        // when
        store.refresh();

        // then
        assertThat(store.load("mlb-808982")).isEmpty();
        assertThat(repository.count()).isZero();
    }

    @Test
    @DisplayName("다시 물었을 때 두 선수가 똑같은 그림을 받으면 저장된 사진을 지키고 7일 뒤에 다시 묻는다")
    void samePictureForTwoPlayersKeepsTheStoredPhotos() {
        // given
        reply(MLB, 200, "face", Map.of("content-type", "image/webp", "etag", "\"v1\""));
        reply(MLB_NO_VALIDATORS, 200, "kim", Map.of("content-type", "image/webp"));
        PhotoStore store = store(DataMode.MLB);
        store.refresh();
        reply(MLB, 200, "plate", Map.of("content-type", "image/webp", "etag", "\"plate\"")); // 직장폐쇄: 모두에게 같은 기본 그림
        reply(MLB_NO_VALIDATORS, 200, "plate", Map.of("content-type", "image/webp"));
        clock.advance(Duration.ofDays(8));
        Instant askedFrom = clock.instant();

        // when // then
        assertThat(store.refresh()).isZero();
        assertThat(new String(stored("mlb-808982").getData(), StandardCharsets.UTF_8)).isEqualTo("face");
        assertThat(new String(stored("mlb-808975").getData(), StandardCharsets.UTF_8)).isEqualTo("kim");
        assertThat(stored("mlb-808982").getEtag()).isEqualTo("\"v1\""); // 기본 그림의 확인값을 저장본에 붙이지 않는다
        assertThat(stored("mlb-808982").getCheckedAt()).isAfterOrEqualTo(askedFrom); // 7일 뒤에 다시 묻는다

        // given
        clock.advance(Duration.between(clock.instant(), askedFrom.plus(Duration.ofDays(7)).minusSeconds(1)));

        // when
        store.refresh();

        // then
        assertThat(requested.stream().filter(MLB::equals)).hasSize(2); // 7일이 차기 전에는 10분마다 다시 묻지 않는다

        // given
        clock.advance(Duration.ofSeconds(1));

        // when
        store.refresh();

        // then
        assertThat(requested.stream().filter(MLB::equals)).hasSize(3); // 7일이 차면 다시 묻는다
    }

    @Test
    @DisplayName("다시 물었을 때 두 선수가 서로 다른 새 사진을 받으면 둘 다 새 사진으로 바뀐다")
    void differentNewPicturesForTwoPlayersReplaceBothPhotos() {
        // given
        reply(MLB, 200, "face", Map.of("content-type", "image/webp"));
        reply(MLB_NO_VALIDATORS, 200, "kim", Map.of("content-type", "image/webp"));
        PhotoStore store = store(DataMode.MLB);
        store.refresh();
        reply(MLB, 200, "face2", Map.of("content-type", "image/webp"));
        reply(MLB_NO_VALIDATORS, 200, "kim2", Map.of("content-type", "image/webp"));
        clock.advance(Duration.ofDays(8));

        // when // then
        assertThat(store.refresh()).isEqualTo(2);
        assertThat(new String(stored("mlb-808982").getData(), StandardCharsets.UTF_8)).isEqualTo("face2");
        assertThat(new String(stored("mlb-808975").getData(), StandardCharsets.UTF_8)).isEqualTo("kim2");
    }

    @Test
    @DisplayName("사진이 없는 선수가 다른 선수의 저장된 사진과 같은 그림을 받으면 저장하지 않는다")
    void newPictureEqualToAnotherPlayersStoredPhotoIsNotStored() {
        // given
        Photo lee = new Photo("mlb-808982");
        lee.replace(MLB, "image/webp", "plate".getBytes(StandardCharsets.UTF_8),
                Hashes.sha256("plate".getBytes(StandardCharsets.UTF_8)), null, null, clock.instant());
        repository.save(lee); // 7일이 지나지 않아 이번에는 묻지 않는 사진
        reply(MLB_NO_VALIDATORS, 200, "plate", Map.of("content-type", "image/webp"));
        PhotoStore store = store(DataMode.MLB);

        // when // then
        assertThat(store.refresh()).isZero();
        assertThat(repository.findById("mlb-808975")).isEmpty(); // 화면은 이름 첫 글자 원
        assertThat(lastSources.mlbPath(808975L)).isEqualTo("/photos/mlb-808975");
    }

    @Test
    @DisplayName("알려진 MLB 기본 그림은 한 선수만 받아도 저장하지 않는다")
    void knownPlaceholderIsNeverStoredEvenForOnePlayer() {
        // given
        reply(MLB, 200, "face", Map.of("content-type", "image/webp"));
        PhotoStore store = store(DataMode.MLB, Set.of(Hashes.sha256("plate".getBytes(StandardCharsets.UTF_8))));
        store.refresh(); // 김혜성 사진은 원본에 없다(404): 이번에 그림을 받는 선수는 이정후 한 명뿐이다
        reply(MLB, 200, "plate", Map.of("content-type", "image/webp"));
        clock.advance(Duration.ofDays(8));

        // when // then
        assertThat(store.refresh()).isZero();
        assertThat(new String(stored("mlb-808982").getData(), StandardCharsets.UTF_8)).isEqualTo("face");
        assertThat(repository.findById("mlb-808975")).isEmpty();
    }

    @Test
    @DisplayName("관리자가 다시 받으면 7일을 기다리지 않고 조건 없이 받아 바뀐 사진으로 바꾼다")
    void refetchDownloadsAtOnceWithoutConditions() {
        // given
        reply(MLB, 200, "face", Map.of("content-type", "image/webp", "etag", "\"v1\""));
        PhotoStore store = store(DataMode.MLB);
        store.refresh();
        reply(MLB, 200, "face2", Map.of("content-type", "image/webp", "etag", "\"v2\""));
        clock.advance(Duration.ofHours(1)); // 7일이 지나지 않았다: 주기 작업이라면 묻지 않는다

        // when
        PhotoStore.Refetch result = store.refetch("mlb-808982");

        // then
        assertThat(result).isEqualTo(PhotoStore.Refetch.SAVED);
        assertThat(new String(stored("mlb-808982").getData(), StandardCharsets.UTF_8)).isEqualTo("face2");
        assertThat(stored("mlb-808982").getFetchedAt()).isEqualTo(clock.instant());
        assertThat(sentHeaders.get(requested.lastIndexOf(MLB))).doesNotContainKeys("If-None-Match", "If-Modified-Since");
    }

    @Test
    @DisplayName("관리자가 다시 받은 사진이 저장본과 같으면 그대로 두고 물어본 시각만 바꾼다")
    void refetchOfTheSamePictureKeepsTheCopy() {
        // given
        reply(MLB, 200, "face", Map.of("content-type", "image/webp"));
        PhotoStore store = store(DataMode.MLB);
        store.refresh();
        Instant fetchedAt = stored("mlb-808982").getFetchedAt();
        clock.advance(Duration.ofHours(1));

        // when
        PhotoStore.Refetch result = store.refetch("mlb-808982");

        // then
        assertThat(result).isEqualTo(PhotoStore.Refetch.UNCHANGED);
        assertThat(stored("mlb-808982").getFetchedAt()).isEqualTo(fetchedAt);
        assertThat(stored("mlb-808982").getCheckedAt()).isEqualTo(clock.instant());
    }

    @Test
    @DisplayName("관리자가 다시 받은 그림이 다른 선수의 저장된 사진과 같으면 저장하지 않고 저장본을 지킨다")
    void refetchOfAnotherPlayersPictureIsNotStored() {
        // given
        reply(MLB, 200, "face", Map.of("content-type", "image/webp"));
        reply(MLB_NO_VALIDATORS, 200, "kim", Map.of("content-type", "image/webp"));
        PhotoStore store = store(DataMode.MLB);
        store.refresh();
        reply(MLB, 200, "kim", Map.of("content-type", "image/webp")); // 사진을 내린 자리의 같은 그림

        // when
        PhotoStore.Refetch result = store.refetch("mlb-808982");

        // then
        assertThat(result).isEqualTo(PhotoStore.Refetch.PLACEHOLDER);
        assertThat(new String(stored("mlb-808982").getData(), StandardCharsets.UTF_8)).isEqualTo("face");
    }

    @Test
    @DisplayName("관리자가 다시 받다가 원본이 실패하면 저장본을 지키고 실패를 알린다")
    void failedRefetchKeepsTheCopy() {
        // given
        reply(MLB, 200, "face", Map.of("content-type", "image/webp"));
        PhotoStore store = store(DataMode.MLB);
        store.refresh();
        reply(MLB, 404, "", Map.of());

        // when
        PhotoStore.Refetch result = store.refetch("mlb-808982");

        // then
        assertThat(result).isEqualTo(PhotoStore.Refetch.FAILED);
        assertThat(new String(stored("mlb-808982").getData(), StandardCharsets.UTF_8)).isEqualTo("face");
    }

    @Test
    @DisplayName("목록에 없는 사진과 우리 편집본은 다시 받지 않고 원본을 부르지 않는다")
    void refetchNeverCallsTheSourceForUnlistedOrOwnFiles() {
        // given
        PhotoStore store = store(DataMode.MLB);
        PhotoStore postingStore = storeWithPostingPlayer("https://kbo.example/roh.jpg", DataMode.MLB);

        // when // then
        assertThat(store.refetch("mlb-1")).isEqualTo(PhotoStore.Refetch.NOT_LISTED);
        assertThat(postingStore.refetch("kbo-si-hwan-roh-2026")).isEqualTo(PhotoStore.Refetch.BUNDLED);
        assertThat(requested).isEmpty();
    }

    /** DB에 저장된 사진을 다시 읽는다 */
    private Photo stored(String key) {
        return repository.findById(key).orElseThrow();
    }

    private PhotoStore store(DataMode mode) {
        return store(mode, Set.of());
    }

    private PhotoStore store(DataMode mode, Set<String> knownPlaceholders) {
        HttpGetter http = (URI uri, Map<String, String> headers) -> {
            requested.add(uri.toString());
            sentHeaders.add(Map.copyOf(headers));
            Deque<HttpGetter.Reply> queue = replies.get(uri.toString());
            if (queue == null || queue.isEmpty()) {
                return new HttpGetter.Reply(404, Map.of(), new byte[0]);
            }
            return queue.size() > 1 ? queue.poll() : queue.peek();
        };
        PoliteFetcher fetcher = new PoliteFetcher(http, List.of("korleaguer", "ClaudeBot"), clock, clock::advance, false);
        PhotoSources sources = new PhotoSources(
                new RosterProperties(List.of(new RosterProperties.Entry("이정후", 808982L, null, null, null, null, null),
                        new RosterProperties.Entry("김혜성", 808975L, null, null, null, null, null))),
                new Postings(new PostingProperties(List.of(), List.of())),
                new KorleaguerProperties(null, null, null, null,
                        new KorleaguerProperties.Images(true, "https://img.example.com/people/{mlbId}/headshot", null), null));
        lastSources = sources;
        return new PhotoStore(sources, repository, fetcher, mode, clock, knownPlaceholders);
    }

    private PhotoStore storeWithOfficialPhotos(boolean on) {
        PhotoSources sources = new PhotoSources(
                new RosterProperties(List.of(new RosterProperties.Entry("이정후", 808982L, null, null, null, null, null))),
                new Postings(new PostingProperties(List.of(), List.of())),
                new KorleaguerProperties(null, null, null, null,
                        new KorleaguerProperties.Images(on, "https://img.example.com/people/{mlbId}/headshot", null), null));
        return new PhotoStore(sources, repository, fetcher(), DataMode.MLB, clock);
    }

    /** 지난 포스팅 선수 한 명(김하성, 2024 샌디에이고 MLB 사진의 편집본)만 있는 사진 목록 */
    private PhotoStore storeWithPastPhoto(String photoUrl, DataMode mode) {
        PostingProperties.Past kim = new PostingProperties.Past("김하성", 2020, "SD", "2021-01-01", "2020-12-28", 4,
                28_000_000L, null, 64300L, 673490L, 2024, photoUrl, null);
        PhotoSources sources = new PhotoSources(new RosterProperties(List.of()),
                new Postings(new PostingProperties(List.of(), List.of(kim))),
                new KorleaguerProperties(null, null, null, null, new KorleaguerProperties.Images(true, null, null), null));
        return new PhotoStore(sources, repository, fetcher(), mode, clock);
    }

    /** 명단 선수 한 명(이정후)의 과거 소속팀(키움, 2023) 사진 편집본만 있는 사진 목록 */
    private PhotoStore storeWithCareerPhoto(DataMode mode) {
        RosterProperties.Entry lee = new RosterProperties.Entry("이정후", 808982L, null, null, 67341L,
                List.of(new RosterProperties.CareerPhoto("키움 히어로즈", "2017–2023", 2023)), null);
        PhotoSources sources = new PhotoSources(new RosterProperties(List.of(lee)),
                new Postings(new PostingProperties(List.of(), List.of())),
                new KorleaguerProperties(null, null, null, null,
                        new KorleaguerProperties.Images(true, null, "https://kbo.example/{season}/{kboId}.jpg"), null));
        return new PhotoStore(sources, repository, fetcher(), mode, clock);
    }

    /** MLB 사진을 적지 않은 지난 포스팅 선수 한 명(이정후, 2023 포스팅)의 그 시즌 KBO 사진만 있는 사진 목록 */
    private PhotoStore storeWithPostingSeasonPhoto(String kboPhotoTemplate) {
        PostingProperties.Past lee = new PostingProperties.Past("이정후", 2023, "SF", "2024-01-03", "2023-12-12", 6,
                113_000_000L, null, 67341L, null, null, null, null);
        PhotoSources sources = new PhotoSources(new RosterProperties(List.of()),
                new Postings(new PostingProperties(List.of(), List.of(lee))),
                new KorleaguerProperties(null, null, null, null,
                        new KorleaguerProperties.Images(true, null, kboPhotoTemplate), null));
        return new PhotoStore(sources, repository, fetcher(), DataMode.MLB, clock);
    }

    /** 이번 겨울 포스팅 선수 한 명(노시환, 2026 KBO 공식 사진의 편집본)만 있는 사진 목록 */
    private PhotoStore storeWithPostingPlayer(String photoUrl, DataMode mode) {
        PostingProperties.Current roh = new PostingProperties.Current("노시환", "si-hwan-roh", "한화 이글스", "3루수",
                2000, List.of(), "2026-11-02T08:00:00-05:00", "2026-12-01T17:00:00-05:00", null, 2026, photoUrl, null);
        PhotoSources sources = new PhotoSources(new RosterProperties(List.of()),
                new Postings(new PostingProperties(List.of(roh), List.of())),
                new KorleaguerProperties(null, null, null, null, new KorleaguerProperties.Images(true, null, null), null));
        return new PhotoStore(sources, repository, fetcher(), mode, clock);
    }

    private PoliteFetcher fetcher() {
        HttpGetter http = (URI uri, Map<String, String> headers) -> {
            requested.add(uri.toString());
            sentHeaders.add(Map.copyOf(headers));
            Deque<HttpGetter.Reply> queue = replies.get(uri.toString());
            if (queue == null || queue.isEmpty()) {
                return new HttpGetter.Reply(404, Map.of(), new byte[0]);
            }
            return queue.size() > 1 ? queue.poll() : queue.peek();
        };
        return new PoliteFetcher(http, List.of("korleaguer", "ClaudeBot"), clock, clock::advance, false);
    }

    private void reply(String url, int status, String body, Map<String, String> headers) {
        replies.computeIfAbsent(url, k -> new ArrayDeque<>()).clear();
        replies.get(url).add(new HttpGetter.Reply(status, headers, body.getBytes(StandardCharsets.UTF_8)));
    }
}
