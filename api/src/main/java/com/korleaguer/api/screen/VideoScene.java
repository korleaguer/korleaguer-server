package com.korleaguer.api.screen;

import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * 영상 한 개의 장면 종류(이슈 #566). 영상 메뉴는 이 순서로 보여 준다(보자마자 끄는 장면 먼저). 하이라이트 제목의 낱말로 나눈다.
 * 낱말은 운영 2026 영상 180개(한국어 제목)로 정했다: 끝내기 3, 홈런 18, 안타·타점 61, 수비·기타 51, 땅볼·희생 27, ABS 20.
 * 한국어 제목이 아직 없으면(번역 전) 영어 제목으로 나눈다. 영어 규칙은 같은 180개에서 한국어 결과와 177개가 같다.
 * 순수 계산이다.
 */
public enum VideoScene {

    /** 끝내기 */
    WALK_OFF,
    /** 홈런 */
    HOME_RUN,
    /** 안타·타점·도루 */
    HIT,
    /** 수비와 그 밖의 장면(캐치, 실책 득점, 경기 전 장면 등) */
    FIELDING,
    /** 땅볼·희생타·병살·아웃·삼진 */
    OUT,
    /** ABS 챌린지(판정 확인) */
    CHALLENGE;

    // 한국어 낱말. 확인 순서가 뜻이다: 끝내기 → 챌린지 → 수비 쪽 예외 → 홈런 → 아웃 쪽 → 안타 쪽('타점 땅볼 아웃'은 아웃 쪽,
    // '챌린지 후 안타'는 챌린지, '홈런 강탈 캐치'는 수비, '도루 실패'는 아웃 쪽)
    private static final List<String> KO_CHALLENGE = List.of("챌린지", "ABS");
    /** 홈런·안타 낱말이 들어 있어도 수비·기타인 장면: 홈런을 빼앗은 캐치, 몸에 맞는 공 */
    private static final List<String> KO_FIELDING = List.of("강탈", "몸에 맞는");
    private static final List<String> KO_OUT = List.of("땅볼", "희생", "병살", "아웃", "삼진", "뜬공", "도루 실패", "도루 저지");
    private static final List<String> KO_HIT = List.of("안타", "타점", "적시", "루타", "도루");

    private static final Pattern EN_WALK_OFF = Pattern.compile("walk-?off");
    private static final Pattern EN_CHALLENGE = Pattern.compile("\\babs\\b|challenge");
    private static final Pattern EN_FIELDING = Pattern.compile("\\brob(s|bed|bing)?\\b|hit by (a )?pitch");
    private static final Pattern EN_HOME_RUN = Pattern.compile(
            "homer|home run|grand slam|inside-the-park|back-to-back(?! (singles|doubles|triples|hits|walks))");
    private static final Pattern EN_OUT = Pattern.compile(
            "ground ?out|grounder|\\bsac\\b|sacrifice|double play|turns? two|force ?out|strikes? out|strikeout"
                    + "|\\bout\\b|fly ?out|pop fly|lineout|thrown out|caught stealing");
    private static final Pattern EN_HIT = Pattern.compile("single|double|triple|\\brbi\\b|\\bhits?\\b|hitting streak|steal|stolen");

    /** 제목으로 장면 종류를 고른다. 한국어 제목이 있으면 그것으로, 없으면 영어 제목으로. 둘 다 없으면 FIELDING */
    public static VideoScene of(String titleKo, String title) {
        if (titleKo != null && !titleKo.isBlank()) {
            return ofKorean(titleKo);
        }
        return title == null ? FIELDING : ofEnglish(title.toLowerCase(Locale.ROOT));
    }

    private static VideoScene ofKorean(String t) {
        if (t.contains("끝내기")) {
            return WALK_OFF;
        }
        if (KO_CHALLENGE.stream().anyMatch(t::contains)) {
            return CHALLENGE;
        }
        if (KO_FIELDING.stream().anyMatch(t::contains)) {
            return FIELDING;
        }
        if (t.contains("홈런")) {
            return HOME_RUN;
        }
        if (KO_OUT.stream().anyMatch(t::contains)) {
            return OUT;
        }
        return KO_HIT.stream().anyMatch(t::contains) ? HIT : FIELDING;
    }

    private static VideoScene ofEnglish(String t) {
        if (EN_WALK_OFF.matcher(t).find()) {
            return WALK_OFF;
        }
        if (EN_CHALLENGE.matcher(t).find()) {
            return CHALLENGE;
        }
        if (EN_FIELDING.matcher(t).find()) {
            return FIELDING;
        }
        if (EN_HOME_RUN.matcher(t).find()) {
            return HOME_RUN;
        }
        if (EN_OUT.matcher(t).find()) {
            return OUT;
        }
        return EN_HIT.matcher(t).find() ? HIT : FIELDING;
    }
}
