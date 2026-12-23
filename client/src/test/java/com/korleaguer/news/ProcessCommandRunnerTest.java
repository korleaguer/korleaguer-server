package com.korleaguer.news;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** 프로세스를 띄우는 실행기(ProcessCommandRunner). 셸(/bin/sh)을 실제로 띄워 본다 */
class ProcessCommandRunnerTest {

    private static final Duration ENOUGH = Duration.ofSeconds(20);

    private final ProcessCommandRunner runner = new ProcessCommandRunner();

    @TempDir
    Path directory;

    @Test
    @DisplayName("표준 입력으로 준 한글을 그대로 넘기고 표준 출력과 종료 코드를 받는다")
    void stdinGoesInAndStdoutAndTheExitCodeComeBack() throws Exception {
        // when
        CommandRunner.Finished finished = runner.run(List.of("/bin/sh", "-c", "cat; exit 3"), Map.of(), directory,
                "선수: 노시환\n기사: 포스팅됐다.", ENOUGH);

        // then
        assertThat(finished).isEqualTo(new CommandRunner.Finished(3, "선수: 노시환\n기사: 포스팅됐다."));
    }

    @Test
    @DisplayName("명령에는 넘겨준 환경 변수만 있고 서버 프로세스의 환경 변수는 없다")
    void theCommandSeesOnlyTheEnvironmentItWasGiven() throws Exception {
        // given
        // 이 테스트를 돌리는 프로세스에는 HOME이 있다(없으면 아래 확인이 뜻이 없다)
        assertThat(System.getenv("HOME")).isNotBlank();

        // when
        CommandRunner.Finished finished = runner.run(List.of("/usr/bin/env"), Map.of("ONLY_THIS", "1"), directory, "",
                ENOUGH);

        // then
        assertThat(finished.stdout().lines()).contains("ONLY_THIS=1").noneMatch(line -> line.startsWith("HOME="));
    }

    @Test
    @DisplayName("명령은 받은 폴더에서 돌고, 끝나면 그 폴더에 입력·출력 파일이 남지 않는다")
    void theCommandRunsInTheFolderAndLeavesNoInputOrOutputFilesBehind() throws Exception {
        // when
        CommandRunner.Finished finished = runner.run(List.of("/bin/sh", "-c", "pwd -P"), Map.of(), directory, "기사", ENOUGH);

        // then
        assertThat(Path.of(finished.stdout().strip())).isEqualTo(directory.toRealPath());
        assertThat(filesIn(directory)).isEmpty();
    }

    @Test
    @DisplayName("제한 시간 안에 끝나지 않는 명령은 죽이고, 그때까지 나온 출력과 함께 시간 초과로 알린다")
    void aCommandThatRunsOverTheTimeLimitIsKilledAndItsOutputSoFarIsKept() throws IOException, InterruptedException {
        // given
        long started = System.nanoTime();

        // when
        CommandRunner.Finished finished = runner.run(List.of("/bin/sh", "-c", "echo started; sleep 30; echo done"),
                Map.of("PATH", "/usr/bin:/bin"), directory, "", Duration.ofSeconds(2));

        // then
        assertThat(finished.timedOut()).isTrue();
        assertThat(finished.stdout()).isEqualTo("started\n");
        // 30초를 다 기다리지 않았다
        assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofSeconds(10));
        assertThat(filesIn(directory)).isEmpty();
    }

    @Test
    @DisplayName("입력이나 출력에 깨진 글자가 있어도 그 글자만 바뀌고 나머지는 그대로 오간다")
    void aBrokenCharacterDoesNotStopTheInputOrTheOutput() throws Exception {
        // given
        // 반으로 잘린 이모지, 세 바이트 가운데 두 바이트만 나온 한글
        String halfAnEmoji = "기사 \uD83D";
        String halfASyllable = "printf '\\352\\260'";

        // when
        CommandRunner.Finished finished = runner.run(List.of("/bin/sh", "-c", "cat; " + halfASyllable), Map.of(),
                directory, halfAnEmoji, ENOUGH);

        // then
        assertThat(finished).isEqualTo(new CommandRunner.Finished(0, "기사 ?\uFFFD"));
    }

    @Test
    @DisplayName("없는 명령은 띄우지 못했다고 알리고 파일을 남기지 않는다")
    void aMissingCommandCannotStart() throws IOException {
        // when // then
        assertThatThrownBy(() -> runner.run(List.of(directory.resolve("no-such-command").toString()), Map.of(), directory,
                "", ENOUGH))
                .isInstanceOf(IOException.class);
        assertThat(filesIn(directory)).isEmpty();
    }

    private static List<Path> filesIn(Path directory) throws IOException {
        try (Stream<Path> files = Files.list(directory)) {
            return files.toList();
        }
    }
}
