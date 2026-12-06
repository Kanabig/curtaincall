# 모든 서비스가 같은 Dockerfile을 쓴다: docker build -f docker/service.Dockerfile --build-arg SERVICE=user .
FROM eclipse-temurin:21-jdk-noble AS build
WORKDIR /workspace
COPY gradlew settings.gradle build.gradle gradle.properties ./
COPY gradle gradle
COPY build-logic build-logic
# 빌드 플러그인 의존성만 먼저 받는 레이어. build-logic이 바뀌지 않으면 이미지 캐시(type=gha)로 재사용한다
# Maven Central가 병렬 job의 요청을 429로 거절하는 경우가 있어 간격을 늘려 다섯 번까지 시도한다
RUN n=0; until ./gradlew :build-logic:compileJava --no-daemon --console=plain; do \
      n=$((n+1)); [ "$n" -ge 5 ] && exit 1; sleep $((n*30)); done
COPY libs libs
COPY services services
ARG SERVICE
# cache mount를 쓰면 앞 레이어의 gradle home이 가려지므로 두지 않는다
RUN n=0; until ./gradlew ":services:${SERVICE}:bootJar" --no-daemon --console=plain; do \
      n=$((n+1)); [ "$n" -ge 5 ] && exit 1; sleep $((n*30)); done

FROM eclipse-temurin:21-jre-noble
ARG SERVICE
RUN useradd --system --uid 10001 app
USER app
WORKDIR /app
COPY --from=build /workspace/services/${SERVICE}/build/libs/app.jar app.jar
ENV JAVA_TOOL_OPTIONS="-XX:MaxRAMPercentage=75"
ENTRYPOINT ["java", "-jar", "app.jar"]
