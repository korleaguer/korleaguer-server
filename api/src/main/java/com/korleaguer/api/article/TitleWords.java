package com.korleaguer.api.article;

import java.util.Locale;
import java.util.regex.Pattern;

/** 뉴스 탭 검색(NewsListFinder)이 기사 제목에 검색어가 있는지 보는 규칙 */
final class TitleWords {

    /** 영문·숫자만으로 된 말(FA 등). 이런 말은 낱말 단위로만 찾는다('DFA'·'fans' 속의 fa는 아니다) */
    private static final Pattern LATIN_WORD = Pattern.compile("[A-Za-z0-9 ]+");

    private TitleWords() {
    }

    /**
     * 글에 이 말이 있나(대소문자 상관없이). 한글이 섞인 말은 글자 포함으로, 영문·숫자만으로 된 말은 앞뒤에 다른 영문·숫자가 붙지
     * 않은 것만 본다(FA: 'FA 시장'은 되고 'DFA'·'fans'는 아니다)
     */
    static boolean mentions(String text, String word) {
        if (text == null || word == null || word.isBlank()) {
            return false;
        }
        String lower = text.toLowerCase(Locale.ROOT);
        String needle = word.toLowerCase(Locale.ROOT);
        if (!LATIN_WORD.matcher(word).matches()) {
            return lower.contains(needle);
        }
        for (int at = lower.indexOf(needle); at >= 0; at = lower.indexOf(needle, at + 1)) {
            boolean before = at > 0 && isLatinOrDigit(lower.charAt(at - 1));
            int end = at + needle.length();
            boolean after = end < lower.length() && isLatinOrDigit(lower.charAt(end));
            if (!before && !after) {
                return true;
            }
        }
        return false;
    }

    private static boolean isLatinOrDigit(char c) {
        return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9');
    }
}
