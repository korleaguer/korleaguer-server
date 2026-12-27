package com.korleaguer.domain;

import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface NewsArticleRepository extends JpaRepository<NewsArticle, Long> {

    /**
     * 화면에 보일 기사 조건: 선수와 관계없다고 판정된 기사(offTopic = true)와 관리자가 숨긴 기사(hiddenAt, 이슈 #530)를 뺀다.
     * 아직 판정하지 않은 기사(null)는 보인다.
     * 별칭이 a인 NewsArticle에만 붙인다. findPage·findPageMatching·findShownFrom·findLatestBySubject·findLatestShown·
     * findLatestSummarized·findMoveNews와 거론 구단(NewsDestinationRepository.findMentions)이 쓴다.
     * findPublishedBetween은 이 조건 없이 읽고 부르는 쪽이 ShownNews.isShown
     * (NewsArticle.isOffTopic·isHidden)으로 거른다. 조건을 바꾸면 두 곳을 함께 바꾼다
     */
    String SHOWN = "(a.offTopic is null or a.offTopic = false) and a.hiddenAt is null";

    boolean existsBySubjectAndUrlHash(String subject, String urlHash);

    Optional<NewsArticle> findBySubjectAndUrlHash(String subject, String urlHash);

    /**
     * 그 선수의 최근 기사 중 화면에 보일 것(발행 시각이 늦은 순, 같으면 늦게 받은 순). 그 언론사들의, 관계없다고 판정되지
     * 않은 기사만이다(ShownNews.isShown과 같은 뜻).
     * 최근 기사를 넉넉히 읽은 뒤 자바에서 거르면, 관계없는 기사가 최근에 몰린 선수는 보일 기사가 있어도 모자라게
     * 나왔다(이슈 #424, 2026-12 이정후 선수 화면 10건 중 4건). publishers는 비어 있으면 안 된다
     */
    @Query("select a from NewsArticle a where a.subject = :subject and a.publisher in :publishers and " + SHOWN
            + " order by a.publishedAt desc, a.id desc")
    List<NewsArticle> findLatestShown(@Param("subject") String subject,
                                      @Param("publishers") Collection<String> publishers, Pageable page);

    /**
     * 그 선수의 기사 가운데 from~to(양 끝 포함)에 나온 것(낸 순). 기사 페이지가 그 기사와 같은 글을 찾는다: 같은 글은
     * 발행 시각이 가까워(SameArticles.NEAR) 최근 기사만 읽으면 오래된 기사의 사본을 놓친다
     */
    @Query("select a from NewsArticle a where a.subject = :subject and a.publishedAt between :from and :to"
            + " order by a.publishedAt, a.id")
    List<NewsArticle> findPublishedBetween(@Param("subject") String subject, @Param("from") Instant from,
                                           @Param("to") Instant to);

    /**
     * 그 선수의 AI 요약이 있는 기사 중 화면에 보일 것(그 언론사들의, 관계없다고 판정되지 않은 기사, 최근 순).
     * findLatestShown과 같은 이유로 DB에서 거른다(이슈 #424). publishers는 비어 있으면 안 된다
     */
    @Query("select a from NewsArticle a where a.subject = :subject and a.summary is not null"
            + " and a.publisher in :publishers and " + SHOWN
            + " order by a.publishedAt desc, a.id desc")
    List<NewsArticle> findLatestSummarized(@Param("subject") String subject,
                                           @Param("publishers") Collection<String> publishers, Pageable page);

    /**
     * subjects 선수들의 기사 가운데 since 뒤에 나온, 이적 소식 종류가 있는 것(그 언론사들의, 주인공이 아닌 기사는 빼고,
     * 늦은 순). 홈 '이번 겨울 이적 소식'(이슈 #504). subjects·publishers는 비어 있으면 안 된다
     */
    @Query("select a from NewsArticle a where a.subject in :subjects and a.publisher in :publishers"
            + " and a.moveKind is not null and a.publishedAt >= :since and " + SHOWN
            + " order by a.publishedAt desc, a.id desc")
    List<NewsArticle> findMoveNews(@Param("subjects") Collection<String> subjects,
                                   @Param("publishers") Collection<String> publishers, @Param("since") Instant since);

    /**
     * 뉴스 탭 한 쪽의 재료: subjects 선수들의 기사 가운데 그 언론사들의, 선수가 주인공인(AI가 아니라고 하지 않은) 기사를
     * (before, beforeId)보다 오래된 것부터 늦은 순으로. 쪽 넘기기 기준은 발행 시각과 번호다(같은 시각이면 번호가 작은 쪽이 뒤).
     * subjects·publishers는 비어 있으면 안 된다
     */
    @Query("select a from NewsArticle a where a.subject in :subjects and a.publisher in :publishers"
            + " and " + SHOWN
            + " and (a.publishedAt < :before or (a.publishedAt = :before and a.id < :beforeId))"
            + " order by a.publishedAt desc, a.id desc")
    List<NewsArticle> findPage(@Param("subjects") Collection<String> subjects,
                               @Param("publishers") Collection<String> publishers,
                               @Param("before") Instant before, @Param("beforeId") long beforeId, Pageable page);

    /**
     * 선수별 새 기사 수의 재료(이슈 #560): subjects 선수들의 기사 가운데 그 언론사들의, 선수가 주인공인 기사를 from 뒤(같은 시각
     * 포함)에 나온 것만 늦은 순으로. 뉴스 탭 목록(findPage)과 같은 조건이다. subjects·publishers는 비어 있으면 안 된다
     */
    @Query("select a from NewsArticle a where a.subject in :subjects and a.publisher in :publishers"
            + " and " + SHOWN + " and a.publishedAt >= :from"
            + " order by a.publishedAt desc, a.id desc")
    List<NewsArticle> findShownFrom(@Param("subjects") Collection<String> subjects,
                                    @Param("publishers") Collection<String> publishers,
                                    @Param("from") Instant from, Pageable page);

    /**
     * findPage와 같되 제목(원제·한국어 제목)에 검색어가 있고, story를 주면 그 이야기 이름(이슈 #618)이 붙은 기사만(뉴스 탭
     * 검색, 이슈 #158). 요약은 보지 않는다:
     * 목록에는 제목만 보여서, 요약에만 있는 기사는 왜 나왔는지 알 수 없었다(운영 '계약' 45건 중 37건, 이슈 #161).
     * pattern은 소문자로 바꾸고 '%'·'_'·'!'를 '!'로 막은 뒤 앞뒤에 '%'를 붙인 값이다(NewsListFinder.likePattern).
     * 검색어 없이 이야기로만 거르면 '%'다
     */
    @Query("select a from NewsArticle a where a.subject in :subjects and a.publisher in :publishers"
            + " and " + SHOWN
            + " and (lower(a.title) like :pattern escape '!' or lower(coalesce(a.titleKo, '')) like :pattern escape '!')"
            + " and (:story is null or a.story = :story)"
            + " and (a.publishedAt < :before or (a.publishedAt = :before and a.id < :beforeId))"
            + " order by a.publishedAt desc, a.id desc")
    List<NewsArticle> findPageMatching(@Param("subjects") Collection<String> subjects,
                                       @Param("publishers") Collection<String> publishers,
                                       @Param("before") Instant before, @Param("beforeId") long beforeId,
                                       @Param("pattern") String pattern, @Param("story") String story,
                                       Pageable page);

    /**
     * subjects 선수마다 그 언론사들의, 선수가 주인공인 기사 중 가장 최근 발행 시각(뉴스 탭 선수 고르기의 새 기사 표시).
     * 기사가 없는 선수는 빠진다. 비어 있는 목록은 넘기지 않는다
     */
    @Query("select a.subject as subject, max(a.publishedAt) as latest from NewsArticle a"
            + " where a.subject in :subjects and a.publisher in :publishers"
            + " and " + SHOWN + " group by a.subject")
    List<SubjectLatest> findLatestBySubject(@Param("subjects") Collection<String> subjects,
                                            @Param("publishers") Collection<String> publishers);

    /** findLatestBySubject 한 줄: 선수(한글 이름)와 그 선수의 가장 최근 기사 발행 시각 */
    interface SubjectLatest {
        String getSubject();

        Instant getLatest();
    }

    /** 피드가 앞부분이나 사진을 주지 않아 기사 페이지를 읽어야 하는 그 언론사들의 기사(아직 읽지 않았고 시도가 남은 것) */
    @Query("select a from NewsArticle a where a.publisher in :publishers and a.pageReadAt is null"
            + " and (a.leadText is null or a.imageUrl is null) and a.enrichAttempts < :maxAttempts"
            + " and a.publishedAt >= :since order by a.publishedAt desc, a.id desc")
    List<NewsArticle> findNeedingPage(@Param("publishers") Collection<String> publishers,
                                      @Param("maxAttempts") int maxAttempts, @Param("since") Instant since, Pageable page);

    /** 아직 요약이 없는 그 언론사들의 기사(시도 횟수가 남고 since 뒤에 나온 것, 관리자가 숨긴 기사는 빼고, 최근 순) */
    @Query("select a from NewsArticle a where a.publisher in :publishers and a.summary is null and a.hiddenAt is null"
            + " and a.enrichAttempts < :maxAttempts and a.publishedAt >= :since order by a.publishedAt desc, a.id desc")
    List<NewsArticle> findToEnrich(@Param("publishers") Collection<String> publishers,
                                   @Param("maxAttempts") int maxAttempts, @Param("since") Instant since, Pageable page);

    /**
     * 지금과 다른 모델·지시문 판(version)으로 요약한 그 언론사들의 기사(시도 횟수가 남고 since 뒤에 나온 것, 최근 순).
     * 요약 지시문을 바꾸면 이 기사들을 차례로 다시 요약한다. 새 요약을 받을 때까지는 옛 요약을 그대로 보인다.
     * 관리자가 숨긴 기사는 보이지 않으니 다시 요약하지 않는다
     */
    @Query("select a from NewsArticle a where a.publisher in :publishers and a.summary is not null and a.hiddenAt is null"
            + " and (a.summaryModel is null or a.summaryModel <> :version) and a.enrichAttempts < :maxAttempts"
            + " and a.publishedAt >= :since order by a.publishedAt desc, a.id desc")
    List<NewsArticle> findOutdatedSummaries(@Param("publishers") Collection<String> publishers,
                                            @Param("version") String version, @Param("maxAttempts") int maxAttempts,
                                            @Param("since") Instant since, Pageable page);

    /**
     * 행선지 고르기 대상 조건(아래 두 쿼리가 함께 쓴다). 한 번도 고르지 못한 기사는 실패한 판(destinationsModel)이 지금 판과
     * 다르면 횟수와 상관없이 다시 고른다(이슈 #148). 고른 적이 있는 기사는 판이 바뀌었거나 고른 뒤 요약이 붙었을 때 다시 고른다.
     * 관리자가 숨긴 기사(이슈 #530)는 고르지 않는다. 요약이 없는 기사는 요약을 포기했거나, 받은 지 오래돼(summaryWaitUntil
     * 전에 받음) 요약이 곧 붙지 않을 기사만 고른다. 기사 페이지를 막은 언론사는 요약이 늘 '건너뜀'이라 시도로 세지 않아,
     * 기다리기만 하면 주인공 판단을 한 번도 거치지 않는다(이슈 #556)
     */
    String TO_TAG = "((a.destinationsAt is null and (a.destinationsModel is null or a.destinationsModel <> :version"
            + " or a.destinationAttempts < :maxAttempts))"
            + " or (a.destinationsAt is not null and (a.destinationsModel <> :version"
            + " or (a.summary is not null and a.enrichedAt > a.destinationsAt))"
            + " and a.destinationAttempts < :maxAttempts))"
            + " and a.publishedAt >= :since and a.hiddenAt is null"
            + " and (a.summary is not null or a.enrichAttempts >= :summaryGiveUp or a.fetchedAt < :summaryWaitUntil)";

    /**
     * subjects 선수의 기사 가운데 행선지로 거론된 구단을 아직 고르지 않았거나 지금과 다른 판(version)으로 고른 기사(시도 횟수가
     * 남고 since 뒤에 나온 것, 최근 순). 고른 뒤 요약이 붙거나 다시 요약된 기사도 다시 고른다. 요약이 있거나(요약을 읽고
     * 고른다), 요약을 포기했거나 summaryWaitUntil 전에 받아 아직 요약이 없는 기사(제목·앞부분으로 고른다)만.
     * 요약이 곧 붙을 기사는 기다린다.
     * subjects는 비어 있으면 안 된다(빈 목록 in은 DB마다 다르다)
     */
    @Query("select a from NewsArticle a where a.subject in :subjects and " + TO_TAG
            + " order by a.publishedAt desc, a.id desc")
    List<NewsArticle> findToTagDestinations(@Param("subjects") Collection<String> subjects,
                                            @Param("version") String version, @Param("maxAttempts") int maxAttempts,
                                            @Param("summaryGiveUp") int summaryGiveUp,
                                            @Param("summaryWaitUntil") Instant summaryWaitUntil,
                                            @Param("since") Instant since, Pageable page);

    /** findToTagDestinations와 같되 subjects가 아닌 선수의 기사. subjects는 비어 있으면 안 된다 */
    @Query("select a from NewsArticle a where a.subject not in :subjects and " + TO_TAG
            + " order by a.publishedAt desc, a.id desc")
    List<NewsArticle> findToTagDestinationsBesides(@Param("subjects") Collection<String> subjects,
                                                   @Param("version") String version, @Param("maxAttempts") int maxAttempts,
                                                   @Param("summaryGiveUp") int summaryGiveUp,
                                                   @Param("summaryWaitUntil") Instant summaryWaitUntil,
                                                   @Param("since") Instant since, Pageable page);

    /**
     * 이야기 이름(이슈 #618)을 붙일 기사: 아직 보지 않았거나 지금과 다른 판(version)으로 본 것, 답에서 읽지 못했고 시도가 남은 것.
     * since 뒤에 나온 것만, 낸 순(앞 기사에 붙은 이름을 뒤 기사가 이어 쓴다). 화면에 보이지 않는 기사는 뺀다. 주인공이 아닌
     * 기사에 이름을 붙이지 않게, 그 판단(거론 구단 고르기)이 끝났거나 tagGiveUp번 실패해 포기한 기사만 본다
     */
    @Query("select a from NewsArticle a where " + SHOWN + " and a.publishedAt >= :since"
            + " and (a.destinationsAt is not null or a.destinationAttempts >= :tagGiveUp)"
            + " and (a.storyModel is null or a.storyModel <> :version"
            + " or (a.storyAttempts > 0 and a.storyAttempts < :maxAttempts))"
            + " order by a.publishedAt, a.id")
    List<NewsArticle> findToNameStory(@Param("version") String version, @Param("maxAttempts") int maxAttempts,
                                      @Param("tagGiveUp") int tagGiveUp, @Param("since") Instant since, Pageable page);

    /** 이 판이 어느 이야기에도 묶지 않은 since 뒤의 기사(늦은 순). 같은 사건의 둘째 기사가 나오면 이야기가 될 수 있다 */
    @Query("select a from NewsArticle a where " + SHOWN + " and a.publishedAt >= :since"
            + " and a.story is null and a.storyModel = :version and a.storyAttempts = 0"
            + " order by a.publishedAt desc, a.id desc")
    List<NewsArticle> findWithoutStory(@Param("version") String version, @Param("since") Instant since, Pageable page);

    /** 이 판으로 이야기 이름이 붙은 since 뒤의 기사(낸 순). 이 판이 답을 읽지 못해 옛 판 이름이 남은 기사(시도 횟수가 있다)는 뺀다 */
    @Query("select a from NewsArticle a where " + SHOWN + " and a.publishedAt >= :since"
            + " and a.story is not null and a.storyModel = :version and a.storyAttempts = 0 order by a.publishedAt, a.id")
    List<NewsArticle> findWithStory(@Param("version") String version, @Param("since") Instant since);

    /** since 뒤(같은 시각 포함)에 받은 기사 수(관리자 대시보드). 화면에 보이는지와 관계없이 모두 센다 */
    long countByFetchedAtGreaterThanEqual(Instant since);

    /**
     * since 뒤에 받은 기사 가운데 요약을 giveUp번 실패해 더 해 보지 않고, 요약이 없는 것의 수(관리자 대시보드).
     * 아직 다시 해 볼 기사(실패가 giveUp번보다 적다)는 세지 않는다. 요약을 붙이면 시도 횟수가 0으로 돌아가므로
     * (NewsArticle.enriched), 지시문이 바뀌어 다시 요약하다 실패한 기사는 옛 요약이 있어 세지 않는다
     */
    @Query("select count(a) from NewsArticle a where a.fetchedAt >= :since and a.summary is null"
            + " and a.enrichAttempts >= :giveUp")
    long countSummaryGivenUpSince(@Param("since") Instant since, @Param("giveUp") int giveUp);

    /**
     * 관리자 기사 목록 한 쪽(이슈 #530): beforeId보다 번호가 작은 기사를 번호가 큰(늦게 받은) 순으로. 화면에 보이는지와 관계없이
     * 모두 읽는다(숨긴 기사, 주인공이 아닌 기사, 수집을 멈춘 언론사의 기사 포함).
     * subject·publisher가 null이면 거르지 않는다. givenUpOnly면 요약을 giveUp번 실패해 더 해 보지 않고 요약이 없는 기사만
     * (대시보드 countSummaryGivenUpSince와 같은 뜻), hiddenOnly면 관리자가 숨긴 기사만
     */
    @Query("select a from NewsArticle a where a.id < :beforeId"
            + " and (:subject is null or a.subject = :subject) and (:publisher is null or a.publisher = :publisher)"
            + " and (:givenUpOnly = false or (a.summary is null and a.enrichAttempts >= :giveUp))"
            + " and (:hiddenOnly = false or a.hiddenAt is not null)"
            + " order by a.id desc")
    List<NewsArticle> findForAdmin(@Param("beforeId") long beforeId, @Param("subject") String subject,
                                   @Param("publisher") String publisher, @Param("givenUpOnly") boolean givenUpOnly,
                                   @Param("giveUp") int giveUp, @Param("hiddenOnly") boolean hiddenOnly, Pageable page);

    /**
     * 관리자가 기사를 숨긴다(이슈 #530). 숨긴 시각 칸만 바꾼다(기사 전체를 저장하면 수집이 읽어 둔 값과 엇갈린다,
     * NewsArticle.hiddenAt). 이미 숨긴 기사면 처음 숨긴 시각을 그대로 둔다. 바꾼 줄 수
     */
    @Modifying
    @Transactional
    @Query("update NewsArticle a set a.hiddenAt = :at where a.id = :id and a.hiddenAt is null")
    int hide(@Param("id") long id, @Param("at") Instant at);

    /** 숨긴 기사를 되살린다(이슈 #530). 바꾼 줄 수 */
    @Modifying
    @Transactional
    @Query("update NewsArticle a set a.hiddenAt = null where a.id = :id and a.hiddenAt is not null")
    int unhide(@Param("id") long id);

    /** 기사가 있는 선수(한글 이름) 모두, 가나다순(관리자 기사 목록의 선수 고르기) */
    @Query("select distinct a.subject from NewsArticle a order by a.subject")
    List<String> findSubjects();

    /** 기사가 있는 언론사 모두, 가나다순(관리자 기사 목록의 언론사 고르기) */
    @Query("select distinct a.publisher from NewsArticle a order by a.publisher")
    List<String> findPublishers();
}
