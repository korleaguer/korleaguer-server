package com.korleaguer.news;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;

/** 명령 하나를 끝까지 돌리고 표준 출력을 받는다(ClaudeCli가 쓴다). 테스트는 가짜로 바꾼다 */
interface CommandRunner {

    /**
     * 끝난 명령의 종료 코드와 표준 출력(UTF-8).
     *
     * @param timedOut 제한 시간 안에 끝나지 않아 죽였다. stdout은 그때까지 나온 것이고(마지막 줄은 끊겼을 수 있다)
     *                 exitCode는 뜻이 없다
     */
    record Finished(int exitCode, String stdout, boolean timedOut) {

        /** 제한 시간 안에 스스로 끝난 명령 */
        Finished(int exitCode, String stdout) {
            this(exitCode, stdout, false);
        }
    }

    /**
     * @param environment 명령이 받을 환경 변수 전부. 여기 없는 변수는 서버 프로세스에 있어도 넘기지 않는다
     * @param directory   명령을 돌릴 폴더. 입력·출력을 담는 임시 파일도 여기에 만들었다 지운다
     * @param stdin       표준 입력으로 줄 글
     * @param timeout     이 시간 안에 끝나지 않으면 죽이고, 그때까지의 출력을 timedOut으로 돌려준다
     * @throws IOException 명령을 띄우지 못했거나 입력·출력을 다루지 못했다
     */
    Finished run(List<String> command, Map<String, String> environment, Path directory, String stdin, Duration timeout)
            throws IOException, InterruptedException;
}
