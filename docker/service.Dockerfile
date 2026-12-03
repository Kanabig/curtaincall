# 모든 서비스가 같은 Dockerfile을 쓴다: docker build -f docker/service.Dockerfile --build-arg SERVICE=user .
FROM eclipse-temurin:21-jdk-noble AS build
WORKDIR /workspace
COPY gradlew settings.gradle build.gradle gradle.properties ./
COPY gradle gradle
COPY build-logic build-logic
COPY libs libs
COPY services services
ARG SERVICE
# Maven Central의 일시적 429로 의존성 해석이 실패하면 간격을 두고 세 번까지 시도한다
RUN --mount=type=cache,target=/root/.gradle \
    n=0; until ./gradlew ":services:${SERVICE}:bootJar" --no-daemon --console=plain; do \
      n=$((n+1)); [ "$n" -ge 3 ] && exit 1; sleep $((n*20)); done

FROM eclipse-temurin:21-jre-noble
ARG SERVICE
RUN useradd --system --uid 10001 app
USER app
WORKDIR /app
COPY --from=build /workspace/services/${SERVICE}/build/libs/app.jar app.jar
ENV JAVA_TOOL_OPTIONS="-XX:MaxRAMPercentage=75"
ENTRYPOINT ["java", "-jar", "app.jar"]
