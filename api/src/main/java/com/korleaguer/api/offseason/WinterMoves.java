package com.korleaguer.api.offseason;

import com.korleaguer.api.article.SameArticles;
import com.korleaguer.domain.NewsArticle;
import com.korleaguer.domain.NewsArticle.MoveKind;
import com.korleaguer.support.KoreanTime;
import com.korleaguer.support.TeamNames;
import org.jspecify.annotations.Nullable;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;

/**
 * 홈의 '이번 겨울 이적 소식'(GET /api/home의 moves, 이슈 #504). 비시즌에만 있다. 우리 선수 기사에서 AI가 고른 이적 소식
 * 종류(NewsArticle.MoveKind)와 거론 팀으로 만든다. 순수 계산이다(WinterMovesFinder가 DB에서 읽어 넘긴다).
 *
 * @param players 선수마다 최근 RECENT일 안의 가장 최근 소식(트레이드설·이적설·계약) 한 건, 소식이 늦은 순.
 *                최근 소식이 있는 선수가 없으면 빈 목록이다(화면은 카드를 두지 않는다)
 * @param stories 창에 보일 소식(최근 STORIES일 안, 팀 영입 포함). 같은 글을 실은 기사는 한 줄, 늦은 순, 많아야 MAX_STORIES줄
 */
public record WinterMoves(List<Latest> players, List<Story> stories) {

    /** 카드에 둘 소식의 기간. 이보다 오래된 소식만 있는 선수는 카드에서 빠진다 */
    static final Duration RECENT = Duration.ofDays(14);
    /** 창에 보일 소식의 기간 */
    static final Duration STORIES = Duration.ofDays(30);
    static final int MAX_STORIES = 40;
    /** 카드 한 줄이 될 수 있는 종류. 팀 영입은 그 선수가 옮기는 소식이 아니라 창에만 둔다 */
    private static final Set<MoveKind> CARD_KINDS = Set.of(MoveKind.TRADE_RUMOR, MoveKind.FA_RUMOR, MoveKind.SIGNED);

    /**
     * 카드 한 줄.
     *
     * @param kind      TRADE_RUMOR(트레이드설)·FA_RUMOR(이적설)·SIGNED(계약)
     * @param date      그 소식이 나온 날(한국 날짜)
     * @param team      떠나는 쪽 팀(MLB 약어): 소문이면 지금 소속(FA면 마지막 소속), 계약이면 계약 전 소속. 모르면 null
     * @param toTeam    가는 쪽 팀: 그날 기사에서 가장 많이 거론된 팀(계약이면 계약한 팀). 기사에 없으면 null
     * @param teamKo    team의 한글 이름(화면 낭독기가 읽는다). team이 null이면 null
     * @param toTeamKo  toTeam의 한글 이름. toTeam이 null이면 null
     * @param photo     선수 사진 주소(없으면 null)
     * @param photoTeam 사진 속 유니폼 팀(사진 원 바탕색, 없으면 null)
     */
    public record Latest(long playerId, String nameKo, @Nullable String photo, @Nullable String photoTeam,
                         MoveKind kind, LocalDate date, @Nullable String team, @Nullable String toTeam,
                         @Nullable String teamKo, @Nullable String toTeamKo) {
    }

    /**
     * 창의 소식 한 줄(같은 글을 실은 기사 묶음의 대표 기사).
     *
     * @param kind      이적 소식 종류(팀 영입 포함)
     * @param date      대표 기사가 나온 날(한국 날짜)
     * @param toTeam    그 기사에서 거론된 팀(계약이면 계약한 팀). 없으면 null
     * @param toTeamKo  toTeam의 한글 이름. toTeam이 null이면 null
     * @param articleId 대표 기사 번호(기사 페이지 /news/{id})
     * @param titleKo   영어 기사의 한국어 제목(국내 기사면 null)
     * @param alsoBy    같은 글을 실은 다른 언론사
     */
    public record Story(long playerId, String nameKo, MoveKind kind, LocalDate date, @Nullable String toTeam,
                        @Nullable String toTeamKo, long articleId, String title, @Nullable String titleKo, String publisher, List<String> alsoBy) {
    }

    /**
     * 선수 한 명의 재료.
     *
     * @param team       지금 소속 팀(FA면 마지막 소속) 약어. MLB 구단이 아니면 null
     * @param movedTeams 이동 기록에 나온 팀 약어, 최신순(계약 전 소속을 찾는다)
     * @param news       그 선수의 이적 소식 기사(STORIES일 안, 늦은 순)
     */
    public record PlayerNews(long playerId, String nameKo, @Nullable String photo, @Nullable String photoTeam,
                             @Nullable String team, List<String> movedTeams, List<NewsArticle> news) {
    }

    /**
     * @param linkedTeams 기사 번호 → 그 기사에서 '갈 수 있다'(LINKED)로 거론된 팀, 고른 순
     */
    public static WinterMoves of(List<PlayerNews> players, Function<Long, List<String>> linkedTeams, Instant now) {
        List<Latest> latest = players.stream()
                .map(p -> latest(p, linkedTeams, now))
                .filter(Objects::nonNull)
                .sorted(Comparator.comparing(Latest::date).reversed())
                .toList();
        List<Story> stories = players.stream()
                .flatMap(p -> SameArticles.group(p.news()).stream().map(g -> story(p, g, linkedTeams)))
                .sorted(Comparator.comparing(Story::date).reversed().thenComparing(Story::articleId, Comparator.reverseOrder()))
                .limit(MAX_STORIES)
                .toList();
        return new WinterMoves(latest, stories);
    }

    /** 그 선수의 가장 최근 소식. 최근 RECENT일 안에 카드 종류의 기사가 없으면 null */
    static @Nullable Latest latest(PlayerNews p, Function<Long, List<String>> linkedTeams, Instant now) {
        List<NewsArticle> recent = p.news().stream()
                .filter(a -> CARD_KINDS.contains(a.getMoveKind()))
                .filter(a -> !a.getPublishedAt().isBefore(now.minus(RECENT)))
                .toList();
        if (recent.isEmpty()) {
            return null;
        }
        LocalDate date = KoreanTime.kstDate(recent.getFirst().getPublishedAt());
        List<NewsArticle> sameDay = recent.stream().filter(a -> KoreanTime.kstDate(a.getPublishedAt()).equals(date)).toList();
        // 그날 계약 기사가 있으면 계약이 소식이다(그날의 소문 기사는 계약 전 이야기다)
        MoveKind kind = sameDay.stream().anyMatch(a -> a.getMoveKind() == MoveKind.SIGNED)
                ? MoveKind.SIGNED : recent.getFirst().getMoveKind();
        String team = kind == MoveKind.SIGNED ? null : p.team();
        String toTeam = mostLinked(sameDay.stream().filter(a -> a.getMoveKind() == kind).toList(), linkedTeams, team);
        if (kind == MoveKind.SIGNED) {
            team = teamBefore(p, toTeam);
        }
        return new Latest(p.playerId(), p.nameKo(), p.photo(), p.photoTeam(), kind, date, team, toTeam, korean(team),
                korean(toTeam));
    }

    /** 기사들에서 가장 많이 거론된 팀(같으면 늦은 기사에서 먼저 나온 팀). 떠나는 팀은 세지 않는다. 없으면 null */
    private static @Nullable String mostLinked(List<NewsArticle> articles, Function<Long, List<String>> linkedTeams,
                                               @Nullable String leaving) {
        Map<String, Integer> counts = new LinkedHashMap<>();
        for (NewsArticle a : articles) {
            for (String t : linkedTeams.apply(a.getId())) {
                if (!t.equals(leaving)) {
                    counts.merge(t, 1, Integer::sum);
                }
            }
        }
        int most = counts.values().stream().max(Integer::compare).orElse(0);
        // LinkedHashMap은 늦은 기사에서 나온 팀부터라, 같은 수면 늦은 기사의 팀이 먼저다
        return counts.entrySet().stream()
                .filter(e -> e.getValue() == most && most > 0)
                .map(Map.Entry::getKey)
                .findFirst()
                .orElse(null);
    }

    /** 계약 전 소속: 이동 기록에서 계약한 팀이 아닌 가장 최근 팀, 없으면 지금 소속(계약한 팀과 다를 때). 모르면 null */
    private static @Nullable String teamBefore(PlayerNews p, @Nullable String signed) {
        return p.movedTeams().stream()
                .filter(t -> !t.equals(signed))
                .findFirst()
                .orElse(Objects.equals(p.team(), signed) ? null : p.team());
    }

    private static Story story(PlayerNews p, SameArticles.Group g, Function<Long, List<String>> linkedTeams) {
        NewsArticle a = g.article();
        String toTeam = linkedTeams.apply(a.getId()).stream()
                .filter(t -> a.getMoveKind() == MoveKind.SIGNED || !t.equals(p.team()))
                .findFirst()
                .orElse(null);
        return new Story(p.playerId(), p.nameKo(), a.getMoveKind(), KoreanTime.kstDate(a.getPublishedAt()), toTeam,
                korean(toTeam), a.getId(), a.getTitle(), a.getTitleKo(), a.getPublisher(), g.alsoBy());
    }

    private static @Nullable String korean(@Nullable String team) {
        return team == null ? null : TeamNames.korean(team, team);
    }
}
