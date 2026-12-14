# 모든 서비스가 같은 Dockerfile을 쓴다: docker build -f docker/service.Dockerfile --build-arg SERVICE=user .
FROM eclipse-temurin:21-jdk-noble AS plugins
WORKDIR /workspace
COPY gradlew settings.gradle build.gradle gradle.properties ./
COPY gradle gradle
COPY build-logic build-logic
# 빌드 플러그인 의존성만 받는 단계. 서비스와 무관해서 CI는 이 단계를 한 번만 만들어 모든 이미지 job이 캐시로 공유한다
# Maven Central가 병렬 job의 요청을 429로 거절하는 경우가 있어 간격을 늘려 다섯 번까지 시도한다
RUN n=0; until ./gradlew :build-logic:compileJava --no-daemon --console=plain; do \
      n=$((n+1)); [ "$n" -ge 5 ] && exit 1; sleep $((n*30)); done

FROM plugins AS build
COPY libs libs
COPY services services
ARG SERVICE
# cache mount를 쓰면 앞 레이어의 gradle home이 가려지므로 두지 않는다
RUN n=0; until ./gradlew ":services:${SERVICE}:bootJar" --no-daemon --console=plain; do \
      n=$((n+1)); [ "$n" -ge 5 ] && exit 1; sleep $((n*30)); done

FROM eclipse-temurin:21-jre-noble
ARG SERVICE
# base 이미지의 glibc(libc6, libc-bin, locales)에 수정판이 나왔는데 base가 아직 갱신되지 않아 Trivy 스캔이 실패한다.
# 해당 패키지만 올린다(전체 upgrade는 이미지 내용이 빌드 시점마다 달라져 하지 않는다). base가 수정판을 포함하면 이 RUN을 뺀다
RUN apt-get update \
    && apt-get install -y --no-install-recommends --only-upgrade libc6 libc-bin locales \
    && rm -rf /var/lib/apt/lists/*
RUN useradd --system --uid 10001 app
USER app
WORKDIR /app
COPY --from=build /workspace/services/${SERVICE}/build/libs/app.jar app.jar
ENV JAVA_TOOL_OPTIONS="-XX:MaxRAMPercentage=75"
ENTRYPOINT ["java", "-jar", "app.jar"]
