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
import java.util.EnumSet;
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
 * @param players 선수마다 최근 RECENT일 안의 가장 최근 소식(트레이드설·방출설·이적설·계약) 한 건, 소식이 늦은 순. 팀 영입은 그
 *                선수가 옮기는 소식이 아니라 창에만 둔다.
 *                최근 소식이 있는 선수가 없으면 빈 목록이다(화면은 카드를 두지 않는다)
 * @param stories 창에 보일 소식(최근 STORIES일 안, 팀 영입 포함, 계약한 팀이 확인되지 않은 계약 기사는 뺀다). 같은 글을 실은
 *                기사는 한 줄, 늦은 순, 많아야 MAX_STORIES줄
 */
public record WinterMoves(List<Latest> players, List<Story> stories) {

    /** 카드에 둘 소식의 기간. 이보다 오래된 소식만 있는 선수는 카드에서 빠진다 */
    static final Duration RECENT = Duration.ofDays(14);
    /** 창에 보일 소식의 기간 */
    static final Duration STORIES = Duration.ofDays(30);
    static final int MAX_STORIES = 40;
    /**
     * 카드에서 소문으로 다루는 종류: 계약으로 끝나고, 그날 가장 많이 거론된 팀을 가는 쪽으로 둔다(방출설은 이슈 #568).
     * 계약 뒤 방출설도 다른 팀이 거론될 때만 계약을 덮는다. 계약 직후 '안 풀리면 시즌 중 결별' 평가가 이제 방출설로 나뉘어
     * (2026-12 운영 김하성 기사 512·535), 갈 팀 없는 방출설까지 받으면 계약 소식을 다시 가린다
     */
    static final Set<MoveKind> RUMORS = EnumSet.of(MoveKind.TRADE_RUMOR, MoveKind.RELEASE_RUMOR, MoveKind.FA_RUMOR);

    /**
     * 카드 한 줄.
     *
     * @param kind      TRADE_RUMOR(트레이드설)·RELEASE_RUMOR(방출설)·FA_RUMOR(이적설)·SIGNED(계약)
     * @param date      그 소식이 나온 날(한국 날짜). 계약이면 처음 보도된 날
     * @param team      떠나는 쪽 팀(MLB 약어): 소문이면 지금 소속(FA면 마지막 소속), 계약이면 계약 전 소속. 모르면 null
     * @param toTeam    가는 쪽 팀: 그날 기사에서 가장 많이 거론된 팀(계약이면 계약한 팀). 기사에 없으면 null
     * @param teamKo    team의 한글 이름(화면 낭독기가 읽는다). team이 null이면 null
     * @param toTeamKo  toTeam의 한글 이름. toTeam이 null이면 null
     * @param photo     선수 사진 주소(없으면 null)
     * @param photoTeam 사진 속 유니폼 팀(사진 원 바탕색, 없으면 null)
     * @param sentence  무슨 소식인지 말하는 한 문장(그날 기사의 AI 요약에서 고른다). 요약이 없으면 null
     */
    public record Latest(long playerId, String nameKo, @Nullable String photo, @Nullable String photoTeam,
                         MoveKind kind, LocalDate date, @Nullable String team, @Nullable String toTeam,
                         @Nullable String teamKo, @Nullable String toTeamKo, @Nullable String sentence) {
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
     * @param freeAgent  소속이 끝난 FA인가(계약 기사를 이동 기록 없이도 믿는다)
     * @param moves      이동 기록에 나온 팀과 날짜, 최신순(계약 전 소속을 찾고, 계약 기사를 확인한다)
     * @param news       그 선수의 이적 소식 기사(STORIES일 안, 늦은 순)
     */
    public record PlayerNews(long playerId, String nameKo, @Nullable String photo, @Nullable String photoTeam,
                             @Nullable String team, boolean freeAgent, List<Moved> moves, List<NewsArticle> news) {
    }

    /**
     * 이동 기록 한 건: 옮겨 간 팀(없으면 떠난 팀) 약어와 그날.
     *
     * @param arrived 그 팀으로 옮겨 간 기록인가(트레이드·웨이버 영입·계약). FA 선언·방출·부상자 명단 복귀처럼 그 팀에 있던 채로
     *                남은 기록이면 false
     */
    public record Moved(String team, LocalDate date, boolean arrived) {

        /**
         * 새 팀으로 들어오는 이동 기록 종류: 트레이드(TR), 웨이버 영입(CLW), FA 계약(SFA), 계약(SGN). MLB 기록의 '받는 팀'(toTeam)은
         * FA 선언·방출·부상자 명단 복귀에도 원래 팀으로 차 있어서 팀이 있는지로는 가를 수 없다(2026-12 운영: 이정후 9월 부상자 명단
         * 복귀 기록이 'SF로 옮김'으로 세어져 동료의 SF 계약 기사가 이정후 계약으로 통과했다)
         */
        static final Set<String> JOINS = Set.of("TR", "CLW", "SFA", "SGN");

        public static Moved of(String team, LocalDate date, @Nullable String typeCode) {
            return new Moved(team, date, typeCode != null && JOINS.contains(typeCode));
        }
    }

    /**
     * 계약 전 소속을 찾을 때 보는 이동 기록의 기간(계약 보도 날 기준 앞쪽). FA 선언(11월 초)부터 늦은 계약(2월)까지 넣고,
     * 지난 시즌 중 트레이드는 넣지 않는다. FA로 나갔다 같은 팀과 다시 계약하면 이 안의 기록이 모두 그 팀이라 떠나는 팀이 빈다.
     * 계약 중인 선수의 계약 기사도 이 기간(보도 날 앞쪽부터 지금까지)에 그 팀으로 옮긴 기록이 있어야 믿는다
     */
    static final Duration MOVES_BEFORE_SIGNING = Duration.ofDays(120);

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
                .filter(Objects::nonNull)
                .sorted(Comparator.comparing(Story::date).reversed().thenComparing(Story::articleId, Comparator.reverseOrder()))
                .limit(MAX_STORIES)
                .toList();
        return new WinterMoves(latest, stories);
    }

    /**
     * 그 선수의 가장 최근 소식. 최근 RECENT일 안에 없으면 null.
     * <ul>
     *   <li>계약은 처음 보도된 날이 소식의 날이다. 계약 뒤에도 평가·분석 기사가 며칠씩 이어져(2026-11 김하성: 11-25 합의 →
     *       12-05 평가), 마지막 기사 날로 두면 계약 날짜가 밀린다. 계약한 팀은 계약 기사에서 가장 많이 거론된 팀이다.
     *       확인된 팀(signedTeams)이 없는 계약 기사는 세지 않는다.</li>
     *   <li>계약을 처음 보도한 날 뒤에 나온 트레이드설·방출설·이적설이 있으면 그 가장 최근 소문이 소식이다(그 전 소문은 계약으로 끝났다).
     *       가는 팀은 그날 소문 기사에서 가장 많이 거론된 팀이다. 단 계약한 팀·지금 소속 말고 다른 팀이 거론된 소문만 센다.
     *       계약 직후 '안 풀리면 시즌 중 결별할 수도' 같은 계약 평가가 소문으로 나뉘어 계약 소식을 가렸다(2026-12 운영 김하성
     *       11-26). FA로 계약한 선수는 그해 6월 15일 전에는 본인 동의 없이 트레이드할 수 없어, 갈 팀 없는 소문은 계약을 덮을 만하지
     *       않다.</li>
     * </ul>
     */
    static @Nullable Latest latest(PlayerNews p, Function<Long, List<String>> linkedTeams, Instant now) {
        LocalDate since = KoreanTime.kstDate(now.minus(RECENT));
        // 계약한 팀이 확인되지 않은 '계약' 기사는 세지 않는다. 다른 선수의 계약이나 지난 계약 이야기가 잘못 나뉘어도
        // 없는 계약을 만들거나 앞선 소문을 가리지 않게(이슈 #506)
        Function<Long, List<String>> signedTeams = id -> signedTeams(p, id, linkedTeams);
        List<NewsArticle> signed = p.news().stream()
                .filter(a -> a.getMoveKind() == MoveKind.SIGNED && !signedTeams.apply(a.getId()).isEmpty())
                .toList();
        String signedTeam = mostLinked(signed, signedTeams, null);
        LocalDate signedOn = signed.stream()
                .filter(a -> signedTeam == null || signedTeams.apply(a.getId()).contains(signedTeam))
                .map(a -> KoreanTime.kstDate(a.getPublishedAt()))
                .min(Comparator.naturalOrder())
                .orElse(null);
        List<NewsArticle> rumors = p.news().stream()
                .filter(a -> RUMORS.contains(a.getMoveKind()))
                .filter(a -> signedOn == null || (KoreanTime.kstDate(a.getPublishedAt()).isAfter(signedOn)
                        && linkedTeams.apply(a.getId()).stream().anyMatch(t -> !t.equals(signedTeam) && !t.equals(p.team()))))
                .toList();
        if (!rumors.isEmpty()) {
            LocalDate date = KoreanTime.kstDate(rumors.getFirst().getPublishedAt());
            if (date.isBefore(since)) {
                return null;
            }
            MoveKind kind = kind(p, rumors.getFirst());
            List<NewsArticle> sameDay = rumors.stream()
                    .filter(a -> kind(p, a) == kind && KoreanTime.kstDate(a.getPublishedAt()).equals(date))
                    .toList();
            String toTeam = mostLinked(sameDay, linkedTeams, p.team());
            return new Latest(p.playerId(), p.nameKo(), p.photo(), p.photoTeam(), kind, date, p.team(), toTeam,
                    korean(p.team()), korean(toTeam), sentence(p.nameKo(), sameDay, linkedTeams, toTeam));
        }
        if (signedOn == null || signedOn.isBefore(since)) {
            return null;
        }
        String before = teamBefore(p, signedTeam, signedOn);
        List<NewsArticle> firstReports = signed.stream()
                .filter(a -> KoreanTime.kstDate(a.getPublishedAt()).equals(signedOn))
                .toList();
        return new Latest(p.playerId(), p.nameKo(), p.photo(), p.photoTeam(), MoveKind.SIGNED, signedOn, before, signedTeam,
                korean(before), korean(signedTeam), sentence(p.nameKo(), firstReports, signedTeams, signedTeam));
    }

    /**
     * 카드에 보일 한 문장: 그날 기사(늦은 순)의 AI 요약에서 그 선수 이름이 처음 나오는 문장. 여러 선수를 묶은 기사는 첫 문장이
     * 다른 이야기라('한국인 빅리거 4인방이 …') 이름으로 고른다. 이름이 나오는 문장이 없으면 가장 늦은 요약의 첫 문장이다.
     * 가는 팀이 있으면 그 팀이 거론된 기사에서만 고르고, 한 기사가 여러 팀을 거론할 수 있어 그 팀 이름도 함께 나오는 문장이
     * 먼저다. 카드의 로고와 문장이 서로 다른 팀을 말하지 않게 하려는 것이다. 요약은 한 줄에 한 문장이다.
     */
    private static @Nullable String sentence(String nameKo, List<NewsArticle> sameDay, Function<Long, List<String>> linkedTeams,
                                             @Nullable String toTeam) {
        List<String> sentences = sameDay.stream()
                .filter(a -> a.getSummary() != null && (toTeam == null || linkedTeams.apply(a.getId()).contains(toTeam)))
                .flatMap(a -> a.getSummary().lines())
                .map(String::strip)
                .filter(line -> !line.isEmpty())
                .toList();
        List<String> named = sentences.stream().filter(line -> line.contains(nameKo)).toList();
        return named.stream().filter(line -> TeamNames.searchNames(toTeam).stream().anyMatch(line::contains)).findFirst()
                .or(() -> named.stream().findFirst())
                .or(() -> sentences.stream().findFirst())
                .orElse(null);
    }

    /**
     * 계약 기사에 거론된 팀 가운데 믿을 수 있는 계약한 팀. FA면 거론된 팀 모두, 계약 중이면 보도 날 앞쪽 MOVES_BEFORE_SIGNING
     * 뒤로 그 팀으로 옮겨 간 이동 기록이 있는 팀만이다(떠난 기록은 세지 않는다). 계약 중인 선수가 팀을 옮기는 계약은 트레이드나 방출 뒤 계약이라 이동 기록이
     * 남는다. AI가 동료의 계약('○○와 한솥밥')이나 지난 계약 평가를 그 선수의 계약으로 나눈 기사를 거른다(2026-12 운영:
     * 이정후 '켄리 젠슨 SF 계약', 김혜성 '노시환 시애틀 전망'). 이동 기록이 남지 않는 같은 팀 연장 계약은 이 때문에 빠진다
     */
    private static List<String> signedTeams(PlayerNews p, long articleId, Function<Long, List<String>> linkedTeams) {
        List<String> teams = linkedTeams.apply(articleId);
        if (p.freeAgent() || teams.isEmpty()) {
            return teams;
        }
        LocalDate reported = p.news().stream()
                .filter(a -> a.getId() == articleId)
                .map(a -> KoreanTime.kstDate(a.getPublishedAt()))
                .findFirst()
                .orElseThrow();
        LocalDate from = reported.minusDays(MOVES_BEFORE_SIGNING.toDays());
        return teams.stream()
                .filter(t -> p.moves().stream().anyMatch(m -> m.arrived() && m.team().equals(t) && !m.date().isBefore(from)))
                .toList();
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

    /**
     * 계약 전 소속: 계약 보도 전 MOVES_BEFORE_SIGNING 안의 이동 기록에서 계약한 팀이 아닌 가장 최근 팀, 없으면 지금 소속(계약한
     * 팀과 다를 때). 재계약·연장이면 null(몇 년 전 이동의 팀을 떠나는 팀으로 두지 않는다)
     */
    private static @Nullable String teamBefore(PlayerNews p, @Nullable String signed, LocalDate signedOn) {
        LocalDate from = signedOn.minusDays(MOVES_BEFORE_SIGNING.toDays());
        return p.moves().stream()
                .filter(m -> !m.date().isBefore(from))
                .map(Moved::team)
                .filter(t -> !t.equals(signed))
                .findFirst()
                .orElse(Objects.equals(p.team(), signed) ? null : p.team());
    }

    /** 창 한 줄. 계약한 팀이 확인되지 않은 계약 기사는 창에도 두지 않는다(null) */
    private static @Nullable Story story(PlayerNews p, SameArticles.Group g, Function<Long, List<String>> linkedTeams) {
        NewsArticle a = g.article();
        boolean signing = a.getMoveKind() == MoveKind.SIGNED;
        List<String> teams = signing ? signedTeams(p, a.getId(), linkedTeams) : linkedTeams.apply(a.getId());
        if (signing && teams.isEmpty()) {
            return null;
        }
        String toTeam = teams.stream()
                .filter(t -> signing || !t.equals(p.team()))
                .findFirst()
                .orElse(null);
        return new Story(p.playerId(), p.nameKo(), kind(p, a), KoreanTime.kstDate(a.getPublishedAt()), toTeam,
                korean(toTeam), a.getId(), a.getTitle(), a.getTitleKo(), a.getPublisher(), g.alsoBy());
    }

    /**
     * 기사의 이적 소식 종류. FA 선수는 방출될 구단이 없어 방출설을 이적설로 본다(AI는 그 선수가 FA인지 모르고 '원소속팀이
     * 내보낸다'를 방출설로 나눌 수 있다, 이슈 #568)
     */
    private static MoveKind kind(PlayerNews p, NewsArticle a) {
        return p.freeAgent() && a.getMoveKind() == MoveKind.RELEASE_RUMOR ? MoveKind.FA_RUMOR : a.getMoveKind();
    }

    private static @Nullable String korean(@Nullable String team) {
        return team == null ? null : TeamNames.korean(team, team);
    }
}
