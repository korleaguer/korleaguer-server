package com.korleaguer.news;

import com.anthropic.models.messages.OutputConfig;

/**
 * Claude에 한 번 묻는 길. 누구의 자격으로 어디에 보내는지만 구현마다 다르다(ClaudeApi: API 키로 Claude API,
 * ClaudeCli: Claude Code 로그인 토큰으로 Claude Code CLI).
 * 무엇을 묻고 답을 어떻게 다루는지는 부르는 쪽(ClaudeMessages와 그것을 쓰는 세 기능)이 정한다.
 */
interface ClaudeBackend {

    /**
     * 생각(thinking)은 끄고 한 번 묻는다(ClaudeCli는 끌 수 없는 모델에서 답 길이 상한에 생각용 여유를 더한다).
     *
     * @return 모델이 준 글과, 답을 거절했는지·길이 제한에 잘렸는지
     * @throws Rejected    자격 증명이 거절됐다. 바로 다시 물어도 같다
     * @throws Unavailable 이번에는 답을 받지 못했다. 다음에 다시 물으면 될 수 있다
     */
    ClaudeMessages.Reply ask(String model, String system, long maxTokens, OutputConfig.Effort effort, String userMessage);

    /** 자격 증명(API 키 등)이 거절됐다(401·403) */
    final class Rejected extends RuntimeException {

        private final String logged;

        /**
         * @param logged  기능을 쉬게 할 때 로그에 남길 말(예: "the Claude API rejected ANTHROPIC_API_KEY (401)")
         * @param message 부른 쪽에 넘길 실패 이유
         */
        Rejected(String logged, String message, Throwable cause) {
            super(message, cause);
            this.logged = logged;
        }

        String logged() {
            return logged;
        }
    }

    /** 이번 요청이 실패했다(결제·모델 설정, 사용량 제한 429, 서버 문제 5xx·529, 연결 실패, 요청 거절 400) */
    final class Unavailable extends RuntimeException {

        Unavailable(String message, Throwable cause) {
            super(message, cause);
        }
    }
}
