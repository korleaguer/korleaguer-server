package com.korleaguer.domain;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.Collection;
import java.util.List;

public interface NewsDestinationRepository extends JpaRepository<NewsDestination, Long> {

    /** 그 선수 기사 중 since 뒤에 그 언론사들이 낸 기사(주인공이 아닌 기사와 관리자가 숨긴 기사는 빼고)에서 거론된 구단(기사·구단마다 한 줄) */
    @Query("select new com.korleaguer.domain.DestinationMention(d.articleId, d.team, d.stance, a.publishedAt)"
            + " from NewsDestination d, NewsArticle a where a.id = d.articleId and a.subject = :subject"
            + " and a.publishedAt >= :since and a.publisher in :publishers"
            + " and " + NewsArticleRepository.SHOWN)
    List<DestinationMention> findMentions(@Param("subject") String subject, @Param("since") Instant since,
                                          @Param("publishers") Collection<String> publishers);

    /** 그 기사에서 고른 구단(관리자 기사 상세, 이슈 #530) */
    List<NewsDestination> findByArticleIdOrderByIdAsc(Long articleId);

    /** 그 기사들에서 고른 구단(홈 '이번 겨울 이적 소식'이 기사마다 거론 팀을 붙인다). 비어 있는 목록은 넘기지 않는다 */
    List<NewsDestination> findByArticleIdIn(Collection<Long> articleIds);

    /** 그 기사에서 전에 고른 구단을 지운다(지시문 판이 바뀌어 다시 고를 때) */
    @Modifying
    @Transactional
    @Query("delete from NewsDestination d where d.articleId = :articleId")
    void deleteByArticle(@Param("articleId") Long articleId);
}
