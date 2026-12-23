# syntax=docker/dockerfile:1
# 코리거 API 이미지. GitHub Actions(deploy.yml)가 만들어 GHCR에 올린다.
# 1) Gradle로 bootJar를 만들고 2) 레이어별로 풀어(의존성 / 앱 코드) 3) JRE 이미지에 복사한다.
# 코드만 바뀌면 서버는 작은 앱 레이어만 새로 받는다.
# 배포 워크플로는 1)·2)를 러너에서 Gradle 캐시로 미리 하고, 그 결과(extracted/)를 app 단계 대신 넣는다
# (build-contexts: app=build/image). 이미지 안의 Gradle 캐시는 러너가 매번 새것이라 비어 있어서, 여기서 만들면
# 배포마다 Gradle과 라이브러리를 새로 받는다. 로컬에서 그냥 docker build 하면 app 단계가 처음부터 만든다.

FROM eclipse-temurin:21-jdk AS app
WORKDIR /workspace
COPY gradlew settings.gradle build.gradle gradle.properties ./
COPY gradle gradle
# 모듈마다 build.gradle만 먼저 넣는다(settings.gradle의 include와 같게 유지).
COPY core/build.gradle core/
COPY client/build.gradle client/
COPY batch/build.gradle batch/
COPY api/build.gradle api/
COPY member/build.gradle member/
COPY app/build.gradle app/
# 의존성만 먼저 받아 두면 코드만 바뀐 빌드에서 이 단계를 캐시로 건너뛴다.
# 실행 파일을 만드는 app의 의존성이 모든 모듈의 라이브러리를 담는다.
RUN --mount=type=cache,target=/root/.gradle ./gradlew --no-daemon -q :app:dependencies > /dev/null
COPY core/src core/src
COPY client/src client/src
COPY batch/src batch/src
COPY api/src api/src
COPY member/src member/src
COPY app/src app/src
# 테스트는 PR CI에서 이미 돈다. 여기서는 실행할 jar만 만든다.
RUN --mount=type=cache,target=/root/.gradle ./gradlew --no-daemon -q bootJar \
    && cp "$(ls app/build/libs/*.jar | grep -v -- '-plain.jar' | head -n 1)" application.jar \
    && java -Djarmode=tools -jar application.jar extract --layers --destination /extracted

# Claude Code CLI를 받는 apt 저장소의 서명 키. 지문이 Anthropic이 공개한 값과 다르면 빌드가 멈춘다
# (https://code.claude.com/docs/en/setup 의 apt 설치). 키 파일은 CPU 종류와 상관없어 빌드하는 기계의 CPU로 돌린다.
FROM --platform=$BUILDPLATFORM eclipse-temurin:21-jre AS claude-key
RUN apt-get update \
    && apt-get install -y --no-install-recommends curl gnupg \
    && curl -fsSL https://downloads.claude.ai/keys/claude-code.asc -o /claude-code.asc \
    && test "$(gpg --show-keys --with-colons /claude-code.asc | awk -F: '$1=="fpr"{print $10; exit}')" \
        = "31DDDE24DDFAB679F42D7BD2BAA929FF1A7ECACE"

FROM eclipse-temurin:21-jre
# Claude Code CLI 판. 기사 요약을 Claude Code 로그인 토큰으로 돌릴 때 쓴다(news.ClaudeCli, 이슈 #603).
# 판을 고정한다: ClaudeCli가 넘기는 옵션과 읽는 출력 모양을 이 판에서 확인했다. 올리는 법은 deploy/README.md 'AI 요약 자격 증명'.
ARG CLAUDE_CODE_VERSION=2.1.352-1
COPY --from=claude-key /claude-code.asc /etc/apt/keyrings/claude-code.asc
# 헬스체크용 curl과 Claude Code CLI(/usr/bin/claude, 약 340MB). 나머지는 JRE 이미지 그대로 쓴다.
RUN echo "deb [signed-by=/etc/apt/keyrings/claude-code.asc] https://downloads.claude.ai/claude-code/apt/stable stable main" \
        > /etc/apt/sources.list.d/claude-code.list \
    && apt-get update \
    && apt-get install -y --no-install-recommends curl "claude-code=${CLAUDE_CODE_VERSION}" \
    && rm -rf /var/lib/apt/lists/* \
    && useradd --system --uid 10001 --home-dir /app --shell /usr/sbin/nologin app
WORKDIR /app
COPY --from=app /extracted/dependencies/ ./
COPY --from=app /extracted/spring-boot-loader/ ./
COPY --from=app /extracted/snapshot-dependencies/ ./
COPY --from=app /extracted/application/ ./
USER app
# 힙은 576MB까지 쓰고, 메모리가 모자라면 멈춰 다시 띄워지게 한다. 힙을 컨테이너 상한의 비율로 잡지 않는 것은
# Claude Code CLI 프로세스(한 번에 하나, 150~200MB)가 같은 상한을 나눠 쓰기 때문이다. 컨테이너 상한
# (deploy/compose.yaml의 x-api mem_limit)은 힙 + JVM의 나머지(200~250MB) + CLI에 여유를 더해 잡는다.
# JIT은 C1(빠르고 가벼운 컴파일러)만 쓴다(TieredStopAtLevel=1). 서버(Raspberry Pi 4)처럼 CPU가 빠듯하면
# C2(최적화 컴파일러)가 시동 중 CPU를 크게 잡아 시동이 두 배 넘게 걸린다. 캐시된 응답 위주인 이 API는
# C1만으로도 데운 뒤 응답이 느려지지 않았다(로컬에서 Pi 흉내로 시동 −55%, 메모리 −90MB, 2026-11-11 실측).
ENV JAVA_TOOL_OPTIONS="-Xmx576m -XX:+ExitOnOutOfMemoryError -XX:TieredStopAtLevel=1" \
    KORLEAGUER_DATA_SOURCE=mlb
EXPOSE 8080
# 뜨는 중(시작 유예 90초)에는 2초마다 확인해 뜨자마자 healthy가 되게 한다(Docker 25+). 그 뒤로는 10초마다.
HEALTHCHECK --interval=10s --timeout=3s --start-period=90s --start-interval=2s --retries=3 \
    CMD curl -fsS http://127.0.0.1:8080/actuator/health > /dev/null || exit 1
ENTRYPOINT ["java", "-jar", "application.jar"]
