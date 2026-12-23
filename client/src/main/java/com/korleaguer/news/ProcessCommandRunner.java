package com.korleaguer.news;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * 운영에서 쓰는 CommandRunner: 프로세스를 띄운다.
 * 입력과 출력은 파이프가 아니라 임시 파일로 잇는다. 파이프는 받는 쪽이 읽지 않으면 쓰는 쪽이 멈추는데, 파일은 그럴 일이 없어
 * 프로세스가 끝나기만 기다리면 된다.
 */
final class ProcessCommandRunner implements CommandRunner {

    /** 죽인 프로세스가 사라지기를 기다리는 시간 */
    private static final Duration KILL_WAIT = Duration.ofSeconds(5);

    @Override
    public Finished run(List<String> command, Map<String, String> environment, Path directory, String stdin,
                        Duration timeout) throws IOException, TimeoutException, InterruptedException {
        Path in = Files.createTempFile(directory, "stdin", ".txt");
        Path out = Files.createTempFile(directory, "stdout", ".txt");
        try {
            Files.writeString(in, stdin, StandardCharsets.UTF_8);
            ProcessBuilder builder = new ProcessBuilder(command)
                    .directory(directory.toFile())
                    .redirectInput(in.toFile())
                    .redirectOutput(out.toFile())
                    .redirectError(ProcessBuilder.Redirect.DISCARD);
            // 서버 프로세스의 환경 변수(DB 비밀번호 등)를 물려주지 않는다
            builder.environment().clear();
            builder.environment().putAll(environment);
            Process process = builder.start();
            try {
                if (!process.waitFor(timeout.toMillis(), TimeUnit.MILLISECONDS)) {
                    throw new TimeoutException("did not finish in " + timeout.toSeconds() + " seconds");
                }
                return new Finished(process.exitValue(), Files.readString(out, StandardCharsets.UTF_8));
            } finally {
                kill(process);
            }
        } finally {
            Files.deleteIfExists(in);
            Files.deleteIfExists(out);
        }
    }

    /** 아직 살아 있으면(시간 초과, 기다리다 인터럽트) 그 프로세스가 띄운 것까지 죽인다 */
    private static void kill(Process process) {
        if (!process.isAlive()) {
            return;
        }
        process.descendants().forEach(ProcessHandle::destroyForcibly);
        process.destroyForcibly();
        try {
            process.waitFor(KILL_WAIT.toMillis(), TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
