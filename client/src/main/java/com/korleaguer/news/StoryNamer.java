package com.korleaguer.news;

import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 기사 제목 여러 건을 한 번에 보고, 같은 사건을 다루는 기사끼리 같은 이야기 이름을 붙인다(이슈 #618, ingest.NewsStoryTagger가
 * 부른다). 한 건씩 물으면 같은 사건을 기사마다 다르게 부른다. Claude에 물을 자격 증명이 없으면 OFF다.
 */
public interface StoryNamer {

    StoryNamer OFF = new StoryNamer() {
        @Override
        public boolean enabled() {
            return false;
        }

        @Override
        public Map<Integer, Optional<String>> name(List<KnownStory> known, List<Headline> headlines) {
            return Map.of();
        }

        @Override
        public String version() {
            return null;
        }
    };

    boolean enabled();

    /**
     * @param known     이미 있는 이야기(많은 순). 같은 사건이면 이 이름을 그대로 쓴다
     * @param headlines 이름을 붙일 기사(낸 순)
     * @return headlines의 자리(0부터) → 이야기 이름. 어느 이야기에도 묶이지 않거나 쓸 수 없는 이름이면 빈 값이고, 답에 줄이
     *         없는 기사는 열쇠도 없다. 답을 통째로 읽을 수 없으면(거절, 길이 제한) 빈 Map
     * @throws Summarizer.Failure AI 서비스가 답하지 못했을 때(기사 탓이 아니다. 다음 차례에 다시)
     */
    Map<Integer, Optional<String>> name(List<KnownStory> known, List<Headline> headlines);

    /** 이름을 붙인 모델과 지시문 판(기사마다 적는다. 바뀌면 최근 기사를 다시 붙인다) */
    String version();

    /** 이미 있는 이야기: 이름, 최근 기사 수, 예시 제목 하나 */
    record KnownStory(String name, int count, String example) {
    }

    /** 이름을 붙일 기사: 누구 기사인지(한글 이름)와 제목(영어 기사는 한국어 제목) */
    record Headline(List<String> players, String title) {
        public Headline {
            players = List.copyOf(players);
        }
    }
}
