package com.korleaguer.api.offseason;

import com.korleaguer.api.player.RosterMember;
import com.korleaguer.api.player.RosterProfiles;
import com.korleaguer.config.NewsProperties;
import com.korleaguer.domain.NewsArticle;
import com.korleaguer.domain.NewsArticleRepository;
import com.korleaguer.domain.NewsDestination;
import com.korleaguer.domain.NewsDestinationRepository;
import com.korleaguer.domain.PlayerMoveRepository;
import com.korleaguer.domain.Team;
import com.korleaguer.support.MlbTeams;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 홈의 '이번 겨울 이적 소식'(WinterMoves)을 만든다(이슈 #504). 비시즌일 때만 부른다(BaseballQueryService). DB만 읽는다:
 * 명단 선수의 이적 소식 기사(AI가 고른 종류, 지금 수집하는 언론사, 주인공인 기사), 그 기사의 거론 팀, 계약 전 소속을 찾을 이동 기록.
 */
@Component
public class WinterMovesFinder {

    private final NewsArticleRepository news;
    private final NewsDestinationRepository destinations;
    private final PlayerMoveRepository moves;
    private final RosterProfiles profiles;
    /** 지금 news/sources.yml에 있는 언론사(ShownNews.isShown과 같은 뜻) */
    private final Set<String> publishers;

    public WinterMovesFinder(NewsArticleRepository news, NewsDestinationRepository destinations, PlayerMoveRepository moves,
                             RosterProfiles profiles, NewsProperties newsProperties) {
        this.news = news;
        this.destinations = destinations;
        this.moves = moves;
        this.profiles = profiles;
        this.publishers = newsProperties.publishers();
    }

    public WinterMoves find(List<RosterMember> roster, Instant now) {
        if (roster.isEmpty() || publishers.isEmpty()) {
            return new WinterMoves(List.of(), List.of());
        }
        List<String> names = roster.stream().map(m -> m.player().getNameKo()).toList();
        Map<String, List<NewsArticle>> bySubject = news.findMoveNews(names, publishers, now.minus(WinterMoves.STORIES))
                .stream()
                .collect(Collectors.groupingBy(NewsArticle::getSubject));
        List<Long> articleIds = bySubject.values().stream().flatMap(List::stream).map(NewsArticle::getId).toList();
        Map<Long, List<String>> linked = articleIds.isEmpty() ? Map.of()
                : destinations.findByArticleIdIn(articleIds).stream()
                .filter(d -> d.getStance() == NewsDestination.Stance.LINKED)
                .collect(Collectors.groupingBy(NewsDestination::getArticleId,
                        Collectors.mapping(NewsDestination::getTeam, Collectors.toList())));
        List<WinterMoves.PlayerNews> players = roster.stream()
                .filter(m -> bySubject.containsKey(m.player().getNameKo()))
                .map(m -> new WinterMoves.PlayerNews(m.player().getId(), m.player().getNameKo(),
                        profiles.photoUrl(m.player()), profiles.photoTeamAbbr(m.player(), m.team()), club(m.team()),
                        m.teamEnded(), movesOf(m.player().getId()), bySubject.get(m.player().getNameKo())))
                .toList();
        return WinterMoves.of(players, id -> linked.getOrDefault(id, List.of()), now);
    }

    /** 이동 기록에 나온 MLB 구단 약어와 날짜, 최신순(옮겨 간 쪽, 없으면 떠난 쪽) */
    private List<WinterMoves.Moved> movesOf(long playerId) {
        return moves.findNewestFirst(playerId).stream()
                .filter(m -> m.getMoveDate() != null)
                .map(m -> {
                    Long team = m.getToTeamId() != null ? m.getToTeamId() : m.getFromTeamId();
                    return team != null && MlbTeams.isClub(team)
                            ? new WinterMoves.Moved(MlbTeams.abbreviation(team), m.getMoveDate(), m.getToTeamId() != null) : null;
                })
                .filter(Objects::nonNull)
                .toList();
    }

    private static @Nullable String club(@Nullable Team team) {
        return team != null && MlbTeams.isClub(team.getMlbTeamId()) ? MlbTeams.abbreviation(team.getMlbTeamId()) : null;
    }
}
