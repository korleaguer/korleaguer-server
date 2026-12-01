package com.korleaguer.api.card;

/** 한 줄 소식. tone은 좋은 일인지 안 좋은 일인지, text는 화면에 그대로 쓰는 한국어 문장이다. */
public record CardFact(Tone tone, String text) {

    /** 소식의 결. 응답에는 이름 그대로 나간다(웹이 이 글자로 색을 고른다) */
    public enum Tone {
        /** 좋은 일(주황) */
        HOT,
        /** 안 좋은 일(파랑) */
        COLD
    }
}
