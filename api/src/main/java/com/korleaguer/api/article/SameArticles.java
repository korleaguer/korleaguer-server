package com.korleaguer.api.article;

import com.korleaguer.domain.NewsArticle;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.IntStream;

/**
 * 언론사만 다른 같은 기사(전재)를 목록에서 한 줄로 묶는다(사용자가 고른 '같은 기사 묶기', 11-12, 이슈 #113).
 * 같은 기사: 발행 시각이 NEAR 안이고, 제목 글자(한글·영문·숫자)가 같거나 기사 첫머리(맨 앞 통신사·기자 표시를 뗀 것)의
 * 3글자 조각이 LEAD_OVERLAP 넘게 겹친다. 운영 기사 37건으로 정했다: 제목이 같은 쌍 4개(첫머리 겹침 0.49~0.52)와 연합뉴스
 * 글을 제목만 바꿔 실은 노컷뉴스·SBS(0.48)는 묶이고, 같은 소식을 각자 쓴 연합뉴스·뉴시스(0.39)는 묶이지 않는다.
 * 묶인 쌍은 모두 같은 날 2시간 안에 나왔다.
 */
public final class SameArticles {

    /** 첫머리 3글자 조각이 이만큼(자카드) 넘게 겹치면 같은 기사 */
    static final double LEAD_OVERLAP = 0.45;
    /** 첫머리가 이보다 짧으면(글자만 센다) 견주지 않는다. 짧은 글은 우연히 겹치기 쉽다 */
    static final int MIN_LEAD_LETTERS = 40;
    /**
     * 발행 시각이 이보다 멀면 같은 글로 보지 않는다. 연재 제목처럼 다른 날 같은 제목으로 나온 새 기사가 옛 기사 뒤에 숨지 않고,
     * 잘못 이어진 한 쌍이 먼 기사들까지 한 묶음으로 끌어오지 않게 한다
     */
    static final Duration NEAR = Duration.ofDays(2);

    private static final Pattern NOT_LETTER = Pattern.compile("[^\\p{IsHangul}\\p{IsLatin}\\p{N}]");
    /** 맨 앞 출처 표시: (서울=연합뉴스), [스포츠조선 기자], 【…】 */
    private static final Pattern SOURCE_TAG = Pattern.compile("^\\s*[\\[(【][^\\])】]{0,40}[\\])】]\\s*");
    /** 맨 앞 기자 표시: 김경윤 기자 = */
    private static final Pattern REPORTER = Pattern.compile("^\\s*[가-힣]{2,4}\\s*(?:기자|특파원)\\s*=\\s*");

    private SameArticles() {
    }

    /**
     * 묶음 하나.
     *
     * @param article 목록에 보일 대표 기사: 요약이 있는 기사 가운데 가장 먼저 낸 것(대개 원문을 쓴 언론사), 요약이 없으면 가장 먼저 낸 것
     * @param members 묶인 기사 모두(대표 포함, 낸 순)
     */
    public record Group(NewsArticle article, List<NewsArticle> members) {

        boolean contains(Long id) {
            return members.stream().anyMatch(a -> Objects.equals(a.getId(), id));
        }

        /** 목록 한 줄(대표 기사)에 붙는 같은 글을 실은 다른 언론사. alsoBy(대표)다 */
        public List<String> alsoBy() {
            return alsoBy(article);
        }

        /**
         * 이 묶음의 기사 shown을 보일 때 같은 글을 실은 다른 언론사: 낸 순, 겹치면 한 번, shown의 언론사는 빼고.
         * 목록 한 줄은 대표 기사로, 기사 페이지(GET /api/news/{id})는 지금 보는 기사로 센다. 기사 페이지는 대표가 아닌 사본도
         * 열 수 있어서다(옛 링크, 나중에 요약이 붙어 대표가 바뀐 묶음). 화면마다 '같은 기사' 언론사가 어긋나지 않게 이 계산은
         * 여기 하나만 둔다(이슈 #180)
         */
        List<String> alsoBy(NewsArticle shown) {
            Set<String> others = new LinkedHashSet<>();
            members.stream().map(NewsArticle::getPublisher)
                    .filter(p -> !p.equals(shown.getPublisher()))
                    .forEach(others::add);
            return List.copyOf(others);
        }
    }

    /**
     * 기사 목록(어떤 순서든)을 같은 기사끼리 묶는다. 묶음은 대표 기사의 늦은 순이다.
     * 같은 기사는 NEAR 안에 나온 것뿐이라, 발행 시각 순으로 늘어놓고 NEAR 안의 기사끼리만 견준다(모든 쌍을 견주지 않아
     * 기사가 많아도 느려지지 않는다. 견주는 쌍이 같아 묶음도 같다, 이슈 #167)
     */
    public static List<Group> group(List<NewsArticle> articles) {
        List<NewsArticle> list = List.copyOf(articles);
        int[] parent = new int[list.size()];
        for (int i = 0; i < parent.length; i++) {
            parent[i] = i;
        }
        List<Instant> times = list.stream().map(NewsArticle::getPublishedAt).toList();
        List<String> titles = list.stream().map(a -> letters(a.getTitle())).toList();
        List<Set<String>> leads = list.stream().map(a -> trigrams(a.getLeadText())).toList();
        int[] byTime = IntStream.range(0, list.size()).boxed()
                .sorted(Comparator.comparing(times::get))
                .mapToInt(Integer::intValue)
                .toArray();
        for (int a = 0; a < byTime.length; a++) {
            int i = byTime[a];
            for (int b = a + 1; b < byTime.length; b++) {
                int j = byTime[b];
                if (!near(times.get(i), times.get(j))) {
                    break; // 뒤는 더 늦게 나온 기사뿐이라 더 멀다
                }
                if (same(titles.get(i), leads.get(i), titles.get(j), leads.get(j))) {
                    parent[root(parent, i)] = root(parent, j);
                }
            }
        }
        Map<Integer, List<NewsArticle>> byRoot = new LinkedHashMap<>();
        for (int i = 0; i < list.size(); i++) {
            byRoot.computeIfAbsent(root(parent, i), k -> new ArrayList<>()).add(list.get(i));
        }
        Comparator<NewsArticle> firstPublished = Comparator.comparing(NewsArticle::getPublishedAt)
                .thenComparing(a -> a.getId() == null ? Long.MAX_VALUE : a.getId());
        return byRoot.values().stream()
                .map(members -> {
                    List<NewsArticle> ordered = members.stream().sorted(firstPublished).toList();
                    NewsArticle lead = ordered.stream().filter(a -> a.getSummary() != null).findFirst()
                            .orElse(ordered.getFirst());
                    return new Group(lead, ordered);
                })
                .sorted(Comparator.comparing((Group g) -> g.article().getPublishedAt()).reversed()
                        .thenComparing(g -> g.article().getId() == null ? Long.MIN_VALUE : g.article().getId(),
                                Comparator.reverseOrder()))
                .toList();
    }

    /** 두 기사가 같은 글인지(NEAR 안에 나왔고, 제목 글자가 같거나 첫머리가 거의 같다) */
    static boolean same(NewsArticle a, NewsArticle b) {
        return near(a.getPublishedAt(), b.getPublishedAt())
                && same(letters(a.getTitle()), trigrams(a.getLeadText()), letters(b.getTitle()), trigrams(b.getLeadText()));
    }

    private static boolean near(Instant a, Instant b) {
        return Duration.between(a, b).abs().compareTo(NEAR) <= 0;
    }

    private static boolean same(String titleA, Set<String> leadA, String titleB, Set<String> leadB) {
        if (!titleA.isEmpty() && titleA.equals(titleB)) {
            return true;
        }
        if (leadA.isEmpty() || leadB.isEmpty()) {
            return false;
        }
        Set<String> common = new HashSet<>(leadA);
        common.retainAll(leadB);
        Set<String> all = new HashSet<>(leadA);
        all.addAll(leadB);
        return (double) common.size() / all.size() > LEAD_OVERLAP;
    }

    private static int root(int[] parent, int i) {
        while (parent[i] != i) {
            parent[i] = parent[parent[i]];
            i = parent[i];
        }
        return i;
    }

    /** 견줄 글자: 한글·영문·숫자만, 소문자(부호·공백·따옴표 모양이 달라도 같은 제목으로 본다) */
    static String letters(String text) {
        return text == null ? "" : NOT_LETTER.matcher(text).replaceAll("").toLowerCase(Locale.ROOT);
    }

    /** 첫머리의 3글자 조각. 맨 앞 출처·기자 표시는 뗀다(같은 글도 실은 곳마다 다르다). 너무 짧으면 빈 집합 */
    static Set<String> trigrams(String lead) {
        if (lead == null) {
            return Set.of();
        }
        String text = REPORTER.matcher(SOURCE_TAG.matcher(lead).replaceFirst("")).replaceFirst("");
        String letters = letters(text);
        if (letters.codePointCount(0, letters.length()) < MIN_LEAD_LETTERS) {
            return Set.of();
        }
        int[] points = letters.codePoints().toArray();
        Set<String> grams = new HashSet<>();
        for (int i = 0; i + 3 <= points.length; i++) {
            grams.add(new String(points, i, 3));
        }
        return grams;
    }
}
