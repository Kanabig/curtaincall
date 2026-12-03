# syntax=docker/dockerfile:1
# 모든 서비스가 같은 Dockerfile을 쓴다: docker build -f docker/service.Dockerfile --build-arg SERVICE=user .
FROM eclipse-temurin:21-jdk-noble AS build
WORKDIR /workspace
ENV GRADLE_USER_HOME=/gradle-home
ARG SERVICE
COPY gradlew settings.gradle build.gradle gradle.properties ./
COPY gradle gradle
COPY build-logic build-logic
COPY --parents libs/*/build.gradle services/*/build.gradle ./
COPY docker/prefetch.init.gradle docker/prefetch.init.gradle
# 의존성은 소스와 분리한 레이어에 받아 둔다(빌드 스크립트가 같으면 캐시를 재사용).
# Maven Central의 일시적 429를 넘기려고 간격을 늘려 가며 여섯 번까지 시도한다
RUN n=0; until ./gradlew -I docker/prefetch.init.gradle ":services:${SERVICE}:prefetchDependencies" --no-daemon --console=plain; do \
      n=$((n+1)); [ "$n" -ge 6 ] && exit 1; sleep $((n*20)); done
COPY libs libs
COPY services services
RUN n=0; until ./gradlew ":services:${SERVICE}:bootJar" --no-daemon --console=plain; do \
      n=$((n+1)); [ "$n" -ge 6 ] && exit 1; sleep $((n*20)); done

FROM eclipse-temurin:21-jre-noble
ARG SERVICE
RUN useradd --system --uid 10001 app
USER app
WORKDIR /app
COPY --from=build /workspace/services/${SERVICE}/build/libs/app.jar app.jar
ENV JAVA_TOOL_OPTIONS="-XX:MaxRAMPercentage=75"
ENTRYPOINT ["java", "-jar", "app.jar"]
