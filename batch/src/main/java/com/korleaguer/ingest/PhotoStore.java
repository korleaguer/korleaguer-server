package com.korleaguer.ingest;

import com.korleaguer.config.DataMode;
import com.korleaguer.domain.Photo;
import com.korleaguer.domain.PhotoRepository;
import com.korleaguer.news.PoliteFetcher;
import com.korleaguer.photo.PhotoLoader;
import com.korleaguer.photo.PhotoSources;
import com.korleaguer.support.Hashes;
import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 선수 사진을 우리가 호스팅한다(원본에서 처음 한 번만 받는다).
 * <ul>
 *   <li>받기는 주기 작업(refresh, 뜰 때 한 번 + 10분마다)만 한다. 화면 요청(load)은 DB 저장본만 읽고 원본 사진 서버를 부르지 않는다
 *       (화면용 API는 DB만 읽는다, ARCHITECTURE.md §3). 저장본이 없으면 빈 값이다(웹은 이름 첫 글자 원).</li>
 *   <li>원본에 마지막으로 물어본 지 7일이 지나면 주기 작업이 조건부 요청(If-None-Match·If-Modified-Since)으로
 *       바뀌었는지만 묻는다. 304거나, 200이어도 본문(SHA-256)이 같으면 다시 쓰지 않는다.
 *       시즌이 정해진 사진(PhotoSources.seasonFixed)은 다시 묻지 않는다.</li>
 *   <li>원본 주소가 바뀌면(명단·포스팅 파일 수정) 주기 작업이 새로 받는다. 새로 받기 전까지, 또 받기에 실패해도 옛 저장본을 그대로 준다.</li>
 *   <li>받기에 실패해도 저장본을 지우지 않는다. 빠진 사진이 있으면 경고 로그를 남기고 다음 주기에 다시 받는다
 *       (원본이 실패로 답했으면 PoliteFetcher가 그 사이트를 쉬게 한 시간이 지난 뒤).</li>
 *   <li>사람 사진이 아닌 그림(알려진 MLB 기본 그림, 여러 선수가 똑같이 받은 그림)은 저장하지 않는다. 저장본을 그대로 주고
 *       (다시 묻기였으면 7일 뒤 또 묻는다), 저장본이 없으면 빈 값이다. MLB는 사진을 내리면(2026-12 직장폐쇄) 모든 선수
 *       주소에서 같은 기본 그림을 준다. 그래서 모두 받은 뒤 견주고 나서 저장한다.</li>
 *   <li>주기 작업은 지금 목록에 없는 이름의 행(사진 이름을 바꾸고 남은 옛 행)을 지운다. 목록이 정상일 때만(공식 사진을 켰고 목록이
 *       비지 않았을 때) 지운다. 끄면 목록이 통째로 비므로 지우지 않는다(다시 켰을 때 받은 사진을 또 받지 않게).</li>
 *   <li>요청 예절은 PoliteFetcher(robots.txt, 사이트당 1초 간격, 실패하면 쉬기)를 따른다. 사진만 받는다(image/*, 2MB까지).
 *       사진 하나가 404·403이면 그 사진만 실패로 보고 사진 서버를 쉬게 하지 않는다(getItem: 다른 선수 사진은 계속 받는다).</li>
 *   <li>샘플 모드는 네트워크를 쓰지 않는다(저장본이 없으면 사진 없음).</li>
 *   <li>우리가 만든 사진(원본 주소 classpath:…, 포스팅 선수·포스팅 선배·과거 소속팀 편집본)은 받지 않고 그 파일을
 *       그대로 준다. 샘플 모드에서도 준다.</li>
 * </ul>
 */
@Component
public class PhotoStore implements PhotoLoader {

    private static final Logger log = LoggerFactory.getLogger(PhotoStore.class);

    static final Duration RECHECK_AFTER = Duration.ofDays(7);
    static final int MAX_BYTES = 2 * 1024 * 1024;
    /**
     * 사람 사진이 아닌 것으로 확인한 MLB 기본 그림의 sha256(우리 주소 틀 w_360·webp로 받았을 때, 2026-12-02 확인).
     * 직장폐쇄로 선수 사진을 내린 자리에 모든 선수에게 같은 그림으로 주는 홈플레이트 무늬와, 사진이 없는 선수에게 주는
     * 빈 실루엣(주소의 d_people:generic… 기본값)이다. 주소 틀이 바뀌면 바이트가 달라 맞지 않지만, 여러 선수가 같은 그림을
     * 받으면 버리는 규칙(placeholders)이 그때도 잡는다. 선수 한 명만 다시 묻는 날을 위해 둔다
     */
    static final Set<String> KNOWN_PLACEHOLDERS = Set.of(
            "295deccd6447d16f44aa17104fa1162b818c4678d91a18e018cd44fc95762ac5",
            "8ea1fb13f3140270a550f4c3a26cfac994bd95bd17fbb579510b06c30163df47");
    // webp를 먼저 달라고 한다(MLB 사진 서버는 Accept에 맞춰 형식을 고른다). avif는 오래된 사파리가 못 읽어 빼 둔다.
    private static final String ACCEPT = "image/webp,image/png;q=0.9,image/jpeg;q=0.9,image/*;q=0.8";

    private final PhotoSources sources;
    private final PhotoRepository photos;
    private final PoliteFetcher fetcher;
    private final DataMode dataMode;
    private final Clock clock;
    private final Object lock = new Object();
    private final Set<String> knownPlaceholders;
    private final Map<String, Photo> bundled = new ConcurrentHashMap<>();
    /** 마지막으로 로그에 알린 빠진 사진·옛 주소 사진·기본 그림을 받은 사진. 같은 상태면 주기마다 다시 경고하지 않는다(lock 안에서만 쓴다) */
    private List<List<String>> reportedGaps = List.of(List.of(), List.of(), List.of());

    @Autowired
    public PhotoStore(PhotoSources sources, PhotoRepository photos, @Qualifier("photoFetcher") PoliteFetcher fetcher,
                      DataMode dataMode, Clock clock) {
        this(sources, photos, fetcher, dataMode, clock, KNOWN_PLACEHOLDERS);
    }

    /** 알려진 기본 그림 목록을 바꿔 넣는다(테스트가 MLB 그림 파일 없이 '알려진 기본 그림' 규칙을 볼 수 있게) */
    PhotoStore(PhotoSources sources, PhotoRepository photos, PoliteFetcher fetcher, DataMode dataMode, Clock clock,
               Set<String> knownPlaceholders) {
        this.sources = sources;
        this.photos = photos;
        this.fetcher = fetcher;
        this.dataMode = dataMode;
        this.clock = clock;
        this.knownPlaceholders = Set.copyOf(knownPlaceholders);
    }

    /**
     * 화면 요청용: DB 저장본만 읽는다(원본 사진 서버를 부르지 않는다). 원본 주소가 바뀌었어도 새로 받기 전까지는 옛 저장본을 준다.
     * 목록에 없는 이름이거나 아직 받지 못했으면 빈 값
     */
    @Override
    public Optional<Photo> load(String key) {
        Optional<String> source = sources.source(key);
        if (source.isEmpty()) {
            return Optional.empty();
        }
        if (PhotoSources.bundled(source.get())) {
            return Optional.of(bundled.computeIfAbsent(key, k -> readBundled(k, source.get())));
        }
        Optional<Photo> stored = photos.findById(key);
        stored.ifPresent(photo -> sources.remember(key, photo.getSha256()));
        return stored;
    }

    /** 서버가 뜰 때 저장된 사진의 해시를 읽어 둔다(주소의 ?v=가 처음부터 붙게). 못 읽어도 주기 작업·요청 때 채워진다 */
    @PostConstruct
    void rememberStoredHashes() {
        try {
            for (PhotoRepository.StoredHash row : photos.findAllHashes()) {
                sources.remember(row.getPhotoKey(), row.getSha256());
            }
        } catch (RuntimeException e) {
            log.warn("photos: could not read stored hashes at startup", e);
        }
    }

    /**
     * 주기 작업: 없는 사진(원본 주소가 바뀐 사진 포함)은 받고, 물어본 지 7일 지난 사진은 바뀌었는지만 묻는다.
     * 받을 것도 물을 것도 없으면 원본을 부르지 않는다(10분마다 돌아도 원본 요청은 늘지 않는다). 새로 받거나 바꾼 사진 수
     */
    public int refresh() {
        if (dataMode == DataMode.SAMPLE) {
            return 0;
        }
        int changed = 0;
        List<String> missing = new ArrayList<>();
        List<String> stale = new ArrayList<>();
        List<String> notPeople = new ArrayList<>();
        synchronized (lock) {
            // 먼저 모두 받고 나서 저장한다: 같은 그림이 여러 선수에게 왔는지 보려면 이번에 받은 것을 다 봐야 한다
            List<Received> received = new ArrayList<>();
            for (Map.Entry<String, String> entry : sources.all().entrySet()) {
                if (PhotoSources.bundled(entry.getValue())) {
                    continue; // 우리 파일이라 받을 것도 물을 것도 없다
                }
                Instant now = clock.instant();
                Optional<Photo> stored = photos.findById(entry.getKey());
                if (stored.isEmpty() || !stored.get().getSourceUrl().equals(entry.getValue())) {
                    Optional<Received> fetched = download(entry.getKey(), entry.getValue(), stored.orElse(null), now);
                    if (fetched.isPresent()) {
                        received.add(fetched.get());
                    } else if (stored.isEmpty()) {
                        missing.add(entry.getKey()); // 화면에는 사진 대신 이름 첫 글자 원이 나간다
                    } else {
                        stale.add(entry.getKey()); // 새 주소에서 못 받아 옛 사진을 그대로 준다
                    }
                } else {
                    sources.remember(entry.getKey(), stored.get().getSha256());
                    if (!PhotoSources.seasonFixed(entry.getKey())
                            && !now.isBefore(stored.get().getCheckedAt().plus(RECHECK_AFTER))) {
                        recheck(stored.get(), now).ifPresent(received::add);
                    }
                }
            }
            Set<String> placeholders = placeholders(received);
            for (Received r : received) {
                if (placeholders.contains(r.sha256())) {
                    notPeople.add(r.key());
                    if (r.recheck()) {
                        r.old().confirm(null, null, r.at()); // 저장본을 지키고 7일 뒤에 다시 묻는다
                        photos.save(r.old());
                    } else if (r.old() == null) {
                        missing.add(r.key());
                    } else {
                        stale.add(r.key());
                    }
                    continue;
                }
                String before = r.old() == null ? null : r.old().getSha256();
                Photo saved = save(r.key(), r.source(), r.old(), r.fetched(), r.at());
                if (!r.recheck() || !saved.getSha256().equals(before)) {
                    changed++;
                }
            }
            removeUnlisted();
            reportGaps(missing, stale, notPeople);
        }
        if (changed > 0) {
            log.info("photos: {} photo(s) fetched or updated", changed);
        }
        return changed;
    }

    /** 관리자가 사진 한 장을 다시 받은 결과(refetch) */
    public enum Refetch {
        /** 새 본문으로 바꿨다(처음 받았거나 그림이 달라졌다) */
        SAVED,
        /** 받았지만 저장본과 같은 그림이라 확인 시각만 바꿨다 */
        UNCHANGED,
        /** 사람 사진이 아닌 그림(MLB 기본 그림, 다른 선수와 같은 그림)이라 저장하지 않았다. 저장본은 그대로다 */
        PLACEHOLDER,
        /** 원본에서 받지 못했다(원본 404, 쉬는 중인 사이트, 이미지가 아닌 응답, 샘플 모드). 저장본은 그대로다 */
        FAILED,
        /** 우리 파일(편집본)이라 받을 것이 없다 */
        BUNDLED,
        /** 사진 목록에 없는 이름이다 */
        NOT_LISTED
    }

    /**
     * 관리자 요청: 사진 한 장을 지금 원본에서 다시 받는다. 7일을 기다리지 않고 조건 없이(If-None-Match 없이) 받는다.
     * 요청 예절(PoliteFetcher), 사람 사진이 아닌 그림 거르기, 저장 규칙은 주기 작업(refresh)과 같다. 주기 작업과 겹치지 않게
     * 같은 잠금을 잡는다(주기 작업이 도는 중이면 끝날 때까지 기다린다)
     */
    public Refetch refetch(String key) {
        Optional<String> source = sources.source(key);
        if (source.isEmpty()) {
            return Refetch.NOT_LISTED;
        }
        if (PhotoSources.bundled(source.get())) {
            return Refetch.BUNDLED;
        }
        synchronized (lock) {
            Instant now = clock.instant();
            Photo old = photos.findById(key).orElse(null);
            Optional<Received> fetched = download(key, source.get(), old, now);
            if (fetched.isEmpty()) {
                return Refetch.FAILED;
            }
            Received received = fetched.get();
            if (placeholders(List.of(received)).contains(received.sha256())) {
                return Refetch.PLACEHOLDER;
            }
            boolean same = old != null && received.sha256().equals(old.getSha256())
                    && source.get().equals(old.getSourceUrl());
            save(key, source.get(), old, received.fetched(), now);
            log.info("photos: {} fetched again by an admin ({})", key, same ? "unchanged" : "saved");
            return same ? Refetch.UNCHANGED : Refetch.SAVED;
        }
    }

    /**
     * 빠진 사진(저장본 없음), 옛 주소 사진(새 주소에서 못 받음), 사람 사진이 아닌 그림을 받은 사진을 알린다.
     * 지난번과 같으면 다시 경고하지 않는다
     */
    private void reportGaps(List<String> missing, List<String> stale, List<String> notPeople) {
        List<List<String>> gaps = List.of(List.copyOf(missing), List.copyOf(stale), List.copyOf(notPeople));
        if (gaps.equals(reportedGaps)) {
            return;
        }
        if (!notPeople.isEmpty()) {
            log.warn("photos: {} came back as a placeholder, not a person (a known MLB placeholder or the same picture"
                    + " as another player); kept the stored photo or the initials", notPeople);
        }
        if (missing.isEmpty() && stale.isEmpty()) {
            log.info("photos: every listed photo is stored");
        } else {
            log.warn("photos: still missing {} (served as initials), still on the old source {} (served as the old photo);"
                    + " will retry on the next runs", missing, stale);
        }
        reportedGaps = gaps;
    }

    /** 지금 목록에 없는 이름의 행을 지운다. 목록이 비었으면(공식 사진을 껐으면) 아무것도 지우지 않는다 */
    private void removeUnlisted() {
        if (!sources.listUsable()) {
            return; // 끄면 목록이 비는 게 정상, 켰는데 비었으면 설정 문제: 어느 쪽이든 받아 둔 사진을 지우지 않는다
        }
        Map<String, String> listed = sources.all();
        List<String> unlisted = new ArrayList<>(new HashSet<>(photos.findAllKeys()));
        unlisted.removeIf(listed::containsKey);
        if (!unlisted.isEmpty()) {
            photos.deleteAllById(unlisted);
            log.info("photos: removed {} unlisted photo row(s): {}", unlisted.size(), unlisted);
        }
    }

    /** 원본에서 받는다(조건 없이). 저장은 refresh가 사람 사진인지 본 뒤에 한다 */
    private Optional<Received> download(String key, String source, Photo old, Instant now) {
        if (dataMode == DataMode.SAMPLE) {
            return Optional.empty();
        }
        Optional<PoliteFetcher.Fetched> fetched = fetcher.getItem(URI.create(source), Map.of("Accept", ACCEPT));
        if (fetched.isEmpty() || !fetched.get().modified() || !usable(fetched.get(), source)) {
            return Optional.empty();
        }
        return Optional.of(new Received(key, source, old, fetched.get(), now, false));
    }

    /** 바뀌었는지만 묻는다. 같으면(304) 확인 시각만 바꾸고, 새 본문이 왔으면 돌려준다(저장은 refresh가 한다) */
    private Optional<Received> recheck(Photo photo, Instant now) {
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("Accept", ACCEPT);
        if (photo.getEtag() != null) {
            headers.put("If-None-Match", photo.getEtag());
        }
        if (photo.getLastModified() != null) {
            headers.put("If-Modified-Since", photo.getLastModified());
        }
        Optional<PoliteFetcher.Fetched> fetched = fetcher.getItem(URI.create(photo.getSourceUrl()), headers);
        if (fetched.isEmpty()) {
            return Optional.empty(); // 원본이 안 되면 저장본을 그대로 두고 다음에 다시 묻는다
        }
        if (!fetched.get().modified()) {
            photo.confirm(fetched.get().etag(), fetched.get().lastModified(), now);
            photos.save(photo);
            return Optional.empty();
        }
        if (!usable(fetched.get(), photo.getSourceUrl())) {
            return Optional.empty();
        }
        return Optional.of(new Received(photo.getPhotoKey(), photo.getSourceUrl(), photo, fetched.get(), now, true));
    }

    /**
     * 사람 사진이 아닌 그림의 해시. 알려진 MLB 기본 그림과, MLB 사진 가운데 두 선수 이상이 똑같이 가진 그림이다
     * (이번에 받은 것과 저장본을 함께 본다). 선수 사진은 사람마다 다르므로, 같은 그림이 여러 선수에게 오면
     * 사진을 내린 자리에 MLB가 넣은 기본 그림이다. MLB 사진(mlb-{선수 번호})만 견준다: 이름 하나가 선수 한 명이다
     * (KBO 시즌 사진은 같은 선수의 다른 시즌이 같은 사진일 수 있다)
     */
    private Set<String> placeholders(List<Received> received) {
        Set<String> result = new HashSet<>(knownPlaceholders);
        if (received.stream().noneMatch(r -> mlbPhoto(r.key()))) {
            return result;
        }
        Map<String, Set<String>> owners = new HashMap<>();
        for (PhotoRepository.StoredHash row : photos.findAllHashes()) {
            if (mlbPhoto(row.getPhotoKey())) {
                owners.computeIfAbsent(row.getSha256(), sha -> new HashSet<>()).add(row.getPhotoKey());
            }
        }
        for (Received r : received) {
            if (mlbPhoto(r.key())) {
                owners.computeIfAbsent(r.sha256(), sha -> new HashSet<>()).add(r.key());
            }
        }
        owners.forEach((sha, keys) -> {
            if (keys.size() > 1) {
                result.add(sha);
            }
        });
        return result;
    }

    private static boolean mlbPhoto(String key) {
        return key.startsWith("mlb-");
    }

    /** 원본에서 받았지만 아직 저장하지 않은 사진. recheck면 같은 주소의 저장본(old)이 바뀌었는지 물은 결과다 */
    private record Received(String key, String source, Photo old, PoliteFetcher.Fetched fetched, Instant at,
                            boolean recheck) {
        String sha256() {
            return Hashes.sha256(fetched.body());
        }
    }

    private Photo save(String key, String source, Photo old, PoliteFetcher.Fetched fetched, Instant now) {
        String sha = Hashes.sha256(fetched.body());
        Photo photo = old == null ? new Photo(key) : old;
        if (old != null && sha.equals(old.getSha256()) && source.equals(old.getSourceUrl())) {
            photo.confirm(fetched.etag(), fetched.lastModified(), now);
        } else {
            photo.replace(source, mediaType(fetched.contentType()), fetched.body(), sha, fetched.etag(),
                    fetched.lastModified(), now);
        }
        Photo result;
        try {
            result = photos.save(photo);
        } catch (DataIntegrityViolationException e) {
            // 같은 사진을 동시에 처음 저장했다. 바깥 트랜잭션이 없어야 잡고 끝난다(DuplicateKeyOutsideTransactionTest)
            result = photos.findById(key).orElse(photo);
        }
        sources.remember(key, result.getSha256());
        return result;
    }

    /**
     * 우리 파일(classpath:photos/….jpg, 투명 바탕 편집본은 ….png)을 읽는다.
     * 앱에 들어 있는 파일이라 DB에 두지 않고 메모리에만 둔다
     */
    private Photo readBundled(String key, String source) {
        String resource = source.substring(PhotoSources.BUNDLED.length());
        try (InputStream in = PhotoStore.class.getClassLoader().getResourceAsStream(resource)) {
            if (in == null) {
                throw new IllegalStateException("bundled photo is missing: " + resource);
            }
            byte[] data = in.readAllBytes();
            Photo photo = new Photo(key);
            String type = resource.endsWith(".png") ? "image/png" : "image/jpeg";
            photo.replace(source, type, data, Hashes.sha256(data), null, null, clock.instant());
            return photo;
        } catch (IOException e) {
            throw new UncheckedIOException("cannot read bundled photo " + resource, e);
        }
    }

    private static boolean usable(PoliteFetcher.Fetched fetched, String source) {
        String type = mediaType(fetched.contentType());
        if (!type.startsWith("image/") || fetched.body().length == 0 || fetched.body().length >= MAX_BYTES) {
            log.warn("photos: {} is not a usable image ({}, {} bytes)", source, type, fetched.body().length);
            return false;
        }
        return true;
    }

    private static String mediaType(String contentType) {
        if (contentType == null) {
            return "application/octet-stream";
        }
        return contentType.split(";", 2)[0].trim().toLowerCase(Locale.ROOT);
    }

}
