package com.korleaguer.news;

import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** 피드와 기사 페이지에서 꺼낸 HTML 조각을 화면에 쓸 글자로 다듬는다: 제목, 첫머리, 사진 주소, HTML 엔티티 */
final class Texts {

    static final int MAX_TITLE = 300;

    private static final Pattern TAG = Pattern.compile("<[^>]{0,200}>");
    private static final Pattern ENTITY = Pattern.compile("&(#x[0-9a-fA-F]{1,6}|#[0-9]{1,7}|[a-zA-Z]{2,8});");
    private static final Map<String, String> NAMED = Map.ofEntries(
            Map.entry("amp", "&"), Map.entry("lt", "<"), Map.entry("gt", ">"), Map.entry("quot", "\""),
            Map.entry("apos", "'"), Map.entry("nbsp", " "), Map.entry("middot", "·"), Map.entry("hellip", "…"),
            Map.entry("lsquo", "‘"), Map.entry("rsquo", "’"), Map.entry("ldquo", "“"), Map.entry("rdquo", "”"),
            Map.entry("ndash", "–"), Map.entry("mdash", "—"), Map.entry("bull", "•"));

    private Texts() {
    }

    /** 제목 다듬기: HTML 태그를 빼고 HTML 엔티티를 풀고 공백을 하나로. 비면 null */
    static String title(String raw) {
        if (raw == null) {
            return null;
        }
        String text = decode(TAG.matcher(raw).replaceAll(" "));
        text = text.replaceAll("[\\s\\u00A0]+", " ").trim();
        if (text.isEmpty()) {
            return null;
        }
        return text.length() > MAX_TITLE ? text.substring(0, MAX_TITLE - 1) + "…" : text;
    }

    static final int MAX_LEAD = 200;
    static final int MAX_IMAGE_URL = 1000;
    private static final Pattern IMG_SRC = Pattern.compile("(?is)<img\\s[^>]*?src\\s*=\\s*[\"']([^\"']+)[\"']");
    private static final Pattern PICTURE = Pattern.compile("(?i)\\.(jpe?g|png|webp|gif|avif)(\\?.*)?$");

    static boolean looksLikePicture(String url) {
        return PICTURE.matcher(url.trim()).find();
    }

    /** HTML 조각의 첫 img 주소. 없으면 null */
    static String firstImage(String html) {
        if (html == null) {
            return null;
        }
        Matcher m = IMG_SRC.matcher(html);
        return m.find() ? m.group(1) : null;
    }

    /**
     * 화면에 쓸 사진 주소로 다듬는다: 엔티티 풀기, //로 시작하면 https:, http는 https로 올린다(https 사이트에서 http 사진은
     * 브라우저가 막는다. https가 안 되는 서버면 화면에서 안 뜨고 대신 선수 사진이 나온다). 쓸 수 없으면 null
     */
    static String imageUrl(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String url = decode(raw.trim());
        if (url.startsWith("//")) {
            url = "https:" + url;
        } else if (url.regionMatches(true, 0, "http://", 0, 7)) {
            url = "https://" + url.substring(7);
        }
        if (!url.regionMatches(true, 0, "https://", 0, 8) || url.length() > MAX_IMAGE_URL || url.contains(" ")) {
            return null;
        }
        return url;
    }
    private static final Pattern BLOCK_END = Pattern.compile("(?i)</p>|<br\\s*/?>|</div>|</h\\d>");
    private static final Pattern ANY_TAG = Pattern.compile("(?s)<[^>]*>");
    // 첫 문단 앞의 '[마이데일리 = 김진성 기자]' 같은 기자 표시
    private static final Pattern BYLINE = Pattern.compile("^\\[[^\\]]{1,40}]\\s*");

    /**
     * 기사 첫머리: 태그·사진을 빼고 문단을 이어 붙여 앞에서 200자 안팎(문장이 끝나는 곳에서 자른다). 비면 null.
     * 맨 앞 기자 표시([언론사 = 기자])는 뺀다(언론사는 화면에 따로 보인다).
     */
    static String lead(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String text = ANY_TAG.matcher(BLOCK_END.matcher(raw).replaceAll("\n")).replaceAll(" ");
        StringBuilder joined = new StringBuilder();
        for (String paragraph : decode(text).split("\n")) {
            String p = paragraph.replaceAll("[\\s\\u00A0]+", " ").trim();
            if (joined.isEmpty()) {
                p = BYLINE.matcher(p).replaceFirst("");
            }
            if (p.isEmpty()) {
                continue;
            }
            if (!joined.isEmpty()) {
                joined.append(' ');
            }
            joined.append(p);
            if (joined.length() >= MAX_LEAD) {
                break;
            }
        }
        String lead = joined.toString().trim();
        if (lead.isEmpty()) {
            return null;
        }
        if (lead.length() <= MAX_LEAD) {
            return lead;
        }
        String head = lead.substring(0, MAX_LEAD);
        int end = Math.max(head.lastIndexOf(". "), head.lastIndexOf("” "));
        return end >= MAX_LEAD / 2 ? head.substring(0, end + 1).trim() : head.trim() + "…";
    }

    /** 앞에서부터 max글자까지만 남긴다. 이모지처럼 두 글자로 된 문자가 끝에서 반으로 잘리면 그 문자는 뺀다 */
    static String cut(String text, int max) {
        if (text.length() <= max) {
            return text;
        }
        return text.substring(0, Character.isHighSurrogate(text.charAt(max - 1)) ? max - 1 : max);
    }

    static String decode(String text) {
        Matcher m = ENTITY.matcher(text);
        StringBuilder out = new StringBuilder();
        while (m.find()) {
            m.appendReplacement(out, Matcher.quoteReplacement(entity(m.group(1), m.group())));
        }
        m.appendTail(out);
        return out.toString();
    }

    private static String entity(String body, String original) {
        try {
            if (body.startsWith("#x")) {
                return new String(Character.toChars(Integer.parseInt(body.substring(2), 16)));
            }
            if (body.startsWith("#")) {
                return new String(Character.toChars(Integer.parseInt(body.substring(1))));
            }
        } catch (IllegalArgumentException e) {
            return original;
        }
        return NAMED.getOrDefault(body, original);
    }
}
