package com.korleaguer.domain;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

import java.time.Instant;
import java.util.List;

/** 기본키는 사진 이름(mlb-808982, kbo-77829-2019)이다. */
public interface PhotoRepository extends JpaRepository<Photo, String> {

    /** 사진 이름만(본문 blob은 읽지 않는다) */
    @Query("select p.photoKey from Photo p")
    List<String> findAllKeys();

    /** 사진 이름과 본문 해시(sha256) 쌍. 본문 blob은 읽지 않는다 */
    @Query("select p.photoKey as photoKey, p.sha256 as sha256 from Photo p")
    List<StoredHash> findAllHashes();

    /** 저장된 사진의 이름·원본 주소·받은 시각·물어본 시각(관리자 사진 목록). 본문 blob은 읽지 않는다 */
    @Query("select p.photoKey as photoKey, p.sourceUrl as sourceUrl, p.fetchedAt as fetchedAt, p.checkedAt as checkedAt"
            + " from Photo p")
    List<StoredInfo> findAllInfo();

    /** 저장된 사진 하나의 이름·원본 주소·받은 시각·물어본 시각 */
    interface StoredInfo {
        String getPhotoKey();

        String getSourceUrl();

        Instant getFetchedAt();

        Instant getCheckedAt();
    }

    /** 저장된 사진 하나의 이름과 본문 해시. 칸 이름으로 꺼내 순서·타입을 컴파일러가 본다 */
    interface StoredHash {
        String getPhotoKey();

        String getSha256();
    }
}
