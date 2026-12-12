package com.korleaguer.api.article;

import java.time.Instant;
import java.util.List;

/**
 * 선수별 새 기사 수(GET /api/news/new-counts, 이슈 #560). NewsListFinder.newCounts가 만든다.
 * 웹은 기기에 마지막 방문 시각을 두고 그 시각을 since로 보낸다. 서버는 누가 언제 왔는지 두지 않는다.
 *
 * @param since  실제로 센 기준 시각. 보낸 since가 NewsListFinder.NEW_COUNT_WINDOW(30일)보다 오래됐으면 지금에서 30일 전으로 자른 값
 * @param counts 보낸 순서대로 선수마다 한 줄. 뉴스 탭에서 고를 수 있는 선수가 아니면(없는 번호, 국내 리그로 돌아간 선수) 빠진다
 */
public record NewArticleCountsResponse(Instant since, List<Count> counts) {

    public NewArticleCountsResponse {
        counts = List.copyOf(counts);
    }

    /**
     * 선수 한 명.
     *
     * @param playerId 선수 번호(보낸 ids의 하나)
     * @param count    since 뒤에 처음 나온 이 선수 기사 수. 뉴스 탭 목록과 같은 기사만 세고, 같은 글을 여러 언론사가 실었으면 한 건이다
     */
    public record Count(long playerId, int count) {
    }
}
