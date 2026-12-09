package com.korleaguer.api.article;

import com.korleaguer.domain.NewsArticle;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.Comparator;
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
    /**
     * BMP 글자(U+0000~U+FFFF)마다 견줄 글자인지(NOT_LETTER에 걸리지 않는지) 미리 본 표. 글마다 정규식으로 거르면 묶는 시간의
     * 4분의 1쯤이 여기에 들었다(이슈 #548). 같은 정규식으로 만든 표라 답이 같다
     */
    private static final BitSet LETTER_CHARS = letterChars();
    /** 맨 앞 출처 표시: (서울=연합뉴스), [스포츠조선 기자], 【…】 */
    private static final Pattern SOURCE_TAG = Pattern.compile("^\\s*[\\[(【][^\\])】]{0,40}[\\])】]\\s*");
    /** 맨 앞 기자 표시: 김경윤 기자 = */
    private static final Pattern REPORTER = Pattern.compile("^\\s*[가-힣]{2,4}\\s*(?:기자|특파원)\\s*=\\s*");
    /** 견주지 않는 첫머리(없거나 너무 짧다) */
    private static final long[] NO_TRIGRAMS = new long[0];
    /** 조각 지문의 long 수(16개 = 1024칸). 첫머리는 모을 때 200자 안팎으로 잘라 두어 조각이 많아야 200개 남짓이라, 다른 글끼리 함께 찍히는 칸은 많지 않다 */
    private static final int MARK_WORDS = 16;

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
        List<Text> texts = list.stream().map(Text::of).toList();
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
                if (same(texts.get(i), texts.get(j))) {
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
        return near(a.getPublishedAt(), b.getPublishedAt()) && same(Text.of(a), Text.of(b));
    }

    private static boolean near(Instant a, Instant b) {
        return Duration.between(a, b).abs().compareTo(NEAR) <= 0;
    }

    /**
     * 견줄 글: 제목 글자(letters), 첫머리의 3글자 조각(trigrams)과 그 지문. 묶을 때 기사마다 한 번만 만든다.
     * 뉴스 탭 첫 쪽 하나를 만들며 견주는 쌍이 3만 4천 개쯤이라(운영 기사 1,060건, 12-09) 견줄 때마다 만들거나 조각 집합을
     * 새로 만들면 그만큼 느려진다(이슈 #548: 쌍마다 집합을 만들던 때 운영에서 4초)
     *
     * @param marks   지문: 조각마다 1024칸 가운데 한 칸(cell)에 찍은 것
     * @param crowded 이미 찍힌 칸에 또 떨어진 조각 수(조각 수 - 찍힌 칸 수)
     */
    private record Text(String title, long[] lead, long[] marks, int crowded) {

        static Text of(NewsArticle a) {
            long[] lead = trigrams(a.getLeadText());
            long[] marks = new long[MARK_WORDS];
            for (long gram : lead) {
                int cell = cell(gram);
                marks[cell >>> 6] |= 1L << cell; // 칸 번호의 위 4비트가 long 자리, 아래 6비트가 그 안의 비트
            }
            int marked = 0;
            for (long word : marks) {
                marked += Long.bitCount(word);
            }
            return new Text(letters(a.getTitle()), lead, marks, lead.length - marked);
        }
    }

    private static boolean same(Text a, Text b) {
        if (!a.title().isEmpty() && a.title().equals(b.title())) {
            return true;
        }
        if (a.lead().length == 0 || b.lead().length == 0) {
            return false;
        }
        int sizes = a.lead().length + b.lead().length;
        // 조각을 다 견주기 전에, 겹칠 수 있는 최대치로도 기준을 넘지 못하면 다른 글이다(대부분의 쌍이 여기서 끝난다).
        // 최대치는 실제로 겹친 수보다 작지 않고 overlaps는 겹친 수가 클수록 참이 되기 쉬우므로, 답은 다 견준 것과 같다
        return overlaps(mostCommon(a, b), sizes) && overlaps(common(a.lead(), b.lead()), sizes);
    }

    /** 두 기사의 조각이 common개 겹치면 기준을 넘나(겹친 수 ÷ 두 기사 조각을 합친 수, LEAD_OVERLAP) */
    private static boolean overlaps(int common, int sizes) {
        return (double) common / (sizes - common) > LEAD_OVERLAP;
    }

    /**
     * 두 기사에 함께 있을 수 있는 조각 수의 최대치(지문만 본다). 함께 있는 조각은 두 지문의 같은 칸에 찍혀 있으므로, 함께 찍힌
     * 칸 수에 한 칸에 둘 이상 떨어진 조각 수(crowded, 두 기사 중 작은 쪽)를 더하면 실제로 겹친 수보다 작지 않다
     */
    private static int mostCommon(Text a, Text b) {
        int both = 0;
        for (int w = 0; w < MARK_WORDS; w++) {
            both += Long.bitCount(a.marks()[w] & b.marks()[w]);
        }
        return Math.min(both + Math.min(a.crowded(), b.crowded()), Math.min(a.lead().length, b.lead().length));
    }

    /** 조각이 찍힐 지문 칸(0~1023): 조각 번호를 골고루 섞어(피보나치 해시) 위 10비트를 쓴다 */
    private static int cell(long gram) {
        return (int) ((gram * 0x9E3779B97F4A7C15L) >>> 54);
    }

    /** 정렬된(겹침 없는) 두 조각 목록에 함께 있는 조각 수. 앞에서부터 나란히 훑는다 */
    private static int common(long[] a, long[] b) {
        int count = 0;
        for (int i = 0, j = 0; i < a.length && j < b.length; ) {
            if (a[i] < b[j]) {
                i++;
            } else if (a[i] > b[j]) {
                j++;
            } else {
                count++;
                i++;
                j++;
            }
        }
        return count;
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
        if (text == null) {
            return "";
        }
        StringBuilder kept = new StringBuilder(text.length());
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (Character.isSurrogate(c)) {
                // BMP 밖 글자(이모지 등)가 섞인 글은 표 대신 정규식으로 거른다(두 칸짜리 글자라 표로 볼 수 없다)
                return NOT_LETTER.matcher(text).replaceAll("").toLowerCase(Locale.ROOT);
            }
            if (LETTER_CHARS.get(c)) {
                kept.append(c);
            }
        }
        return kept.toString().toLowerCase(Locale.ROOT);
    }

    private static BitSet letterChars() {
        BitSet chars = new BitSet(Character.MAX_VALUE + 1);
        for (int c = 0; c <= Character.MAX_VALUE; c++) {
            if (!NOT_LETTER.matcher(String.valueOf((char) c)).matches()) {
                chars.set(c);
            }
        }
        return chars;
    }

    /**
     * 첫머리의 3글자 조각(겹치지 않게, 작은 순). 맨 앞 출처·기자 표시는 뗀다(같은 글도 실은 곳마다 다르다). 너무 짧으면 비어 있다.
     * 조각 하나는 세 글자의 유니코드 번호(각 21비트 안)를 이어 붙인 수 하나다. 글자가 같으면 수가 같고, 다르면 수도 다르다
     */
    static long[] trigrams(String lead) {
        if (lead == null) {
            return NO_TRIGRAMS;
        }
        String text = REPORTER.matcher(SOURCE_TAG.matcher(lead).replaceFirst("")).replaceFirst("");
        int[] points = letters(text).codePoints().toArray();
        if (points.length < MIN_LEAD_LETTERS) {
            return NO_TRIGRAMS;
        }
        long[] grams = new long[points.length - 2];
        for (int i = 0; i < grams.length; i++) {
            grams[i] = ((long) points[i] << 42) | ((long) points[i + 1] << 21) | points[i + 2];
        }
        Arrays.sort(grams);
        int distinct = 0;
        for (long gram : grams) {
            if (distinct == 0 || grams[distinct - 1] != gram) {
                grams[distinct++] = gram;
            }
        }
        return Arrays.copyOf(grams, distinct);
    }
}
