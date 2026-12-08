package com.korleaguer.domain;

import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface HighlightTitleRepository extends JpaRepository<HighlightTitle, Long> {

    List<HighlightTitle> findByTitleEnIn(Collection<String> titles);

    Optional<HighlightTitle> findByTitleEn(String title);

    /**
     * 관리자 번역 목록 한 쪽(이슈 #530): beforeId보다 번호가 작은 번역을 번호가 큰(늦게 옮긴) 순으로. pattern이 null이 아니면
     * 영어 제목이나 한국어 번역에 그 글자가 있는 것만. pattern은 소문자로 바꾸고 '%'·'_'·'!'를 '!'로 막은 뒤 앞뒤에 '%'를 붙인 값이다
     */
    @Query("select h from HighlightTitle h where h.id < :beforeId and (:pattern is null"
            + " or lower(h.titleEn) like :pattern escape '!' or lower(h.titleKo) like :pattern escape '!')"
            + " order by h.id desc")
    List<HighlightTitle> findForAdmin(@Param("beforeId") long beforeId, @Param("pattern") String pattern, Pageable page);
}
