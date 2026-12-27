package com.korleaguer.news;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

/** 이야기 이름 붙이기의 요청 글과 답 읽기(이슈 #618) */
class ClaudeStoryNamerTest {

    @Test
    @DisplayName("번호마다 화살표 뒤의 이름을 읽고 '없음'은 이야기가 없는 기사로 읽는다")
    void readsTheNameAfterTheArrowAndNoneAsNoStory() {
        // when
        Map<Integer, Optional<String>> named = ClaudeStoryNamer.parse("""
                1: 토론토가 김혜성 영입 추천받음 → 김혜성 트레이드설
                2: 다저스가 토로와 계약 -> 다저스 토로 영입
                3: 이정후 자선 행사 참석 → 없음
                """, 3);

        // then
        assertThat(named).containsOnly(
                Map.entry(0, Optional.of("김혜성 트레이드설")),
                Map.entry(1, Optional.of("다저스 토로 영입")),
                Map.entry(2, Optional.empty()));
    }

    @Test
    @DisplayName("굵은 글씨, 따옴표, 마침표, 다른 번호 모양으로 적은 답도 읽는다")
    void readsDecoratedAnswers() {
        // when // then
        assertThat(ClaudeStoryNamer.parse("**1.** 복귀설 → **'키움 복귀설'.**\n2) “MLB 직장폐쇄”\n3：행사 → 없음.", 3)).containsOnly(
                Map.entry(0, Optional.of("키움 복귀설")),
                Map.entry(1, Optional.of("MLB 직장폐쇄")),
                Map.entry(2, Optional.empty()));
    }

    @Test
    @DisplayName("묻지 않은 번호와 설명 줄은 버리고, 답에 없는 기사는 결과에도 없다")
    void ignoresUnknownNumbersAndProseAndLeavesOutMissingLines() {
        // when // then
        assertThat(ClaudeStoryNamer.parse("답입니다\n0: 가 → 키움 복귀설\n2: 나 → 키움 복귀설\n4: 다 → 키움 복귀설", 3))
                .containsOnly(Map.entry(1, Optional.of("키움 복귀설")));
    }

    @Test
    @DisplayName("같은 번호를 다시 적으면 나중에 고쳐 쓴 이름을 쓴다")
    void theLaterLineForTheSameNumberWins() {
        // when // then
        assertThat(ClaudeStoryNamer.parse("1: 가 → 없음\n1: 가 → 키움 복귀설", 1))
                .containsOnly(Map.entry(0, Optional.of("키움 복귀설")));
    }

    @ParameterizedTest(name = "{0} → 쓸 수 있음: {1}")
    @CsvSource({"가나다, false", "가나다라, true", "가나다라마바사아자차카타파하, true", "가나다라마바사아자차카타파하거, false",
            "Toro signing, false", "없음, false", "없음 (한 건뿐), false", "'', false"})
    @DisplayName("이름은 한글이 든 4~14자만 쓴다")
    void aNameHasFourToFourteenLettersWithHangul(String name, boolean usable) {
        // when // then
        assertThat(ClaudeStoryNamer.storyName(name).isPresent()).isEqualTo(usable);
    }

    @Test
    @DisplayName("이미 있는 이야기와 번호를 붙인 제목을 함께 보내고, 제목 속 줄바꿈은 한 줄로 편다")
    void sendsKnownStoriesAndNumberedTitles() {
        // when
        String message = ClaudeStoryNamer.userMessage(
                List.of(new StoryNamer.KnownStory("키움 복귀설", 4, "이정후\n키움으로?")),
                List.of(new StoryNamer.Headline(List.of("이정후", "김하성"), "키움 \"검토\n안 해\""),
                        new StoryNamer.Headline(List.of("김혜성"), "다저스, 토로 영입")));

        // then
        assertThat(message).isEqualTo("""
                이미 있는 이야기:
                - 키움 복귀설 (4건, 예: 이정후 키움으로?)

                기사:
                1. [이정후·김하성] 키움 "검토 안 해"
                2. [김혜성] 다저스, 토로 영입""");
    }

    @Test
    @DisplayName("이미 있는 이야기가 없으면 없다고 적어 보낸다")
    void saysSoWhenThereIsNoKnownStory() {
        // when // then
        assertThat(ClaudeStoryNamer.userMessage(List.of(), List.of(new StoryNamer.Headline(List.of("김혜성"), "제목"))))
                .startsWith("이미 있는 이야기:\n(아직 없음)\n");
    }

    @ParameterizedTest(name = "모델 이름 {0}자")
    @ValueSource(ints = {47, 48})
    @DisplayName("모델 이름과 지시문 버전을 합쳐 50자까지만 기록할 수 있다")
    void theModelAndVersionMustFitTheColumn(int length) {
        // when // then
        assertThat(ClaudeStoryNamer.fitsRecord("m".repeat(length))).isEqualTo(length == 47);
    }
}
