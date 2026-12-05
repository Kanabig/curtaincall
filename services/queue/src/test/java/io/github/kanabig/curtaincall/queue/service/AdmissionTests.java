package io.github.kanabig.curtaincall.queue.service;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.kanabig.curtaincall.queue.QueueIntegrationTest;
import io.github.kanabig.curtaincall.queue.config.QueueProperties;
import io.github.kanabig.curtaincall.queue.dto.QueueStatusResponse;
import io.github.kanabig.curtaincall.queue.repository.QueueRepository;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;

/** [QUE-4~6] 입장 처리, 입장 토큰, 이탈 정리. 시각은 테스트가 넘기므로 기다리지 않는다. */
class AdmissionTests extends QueueIntegrationTest {

    @Autowired
    AdmissionService admission;

    @Autowired
    QueueService queue;

    @Autowired
    QueueRepository repository;

    @Autowired
    QueueProperties properties;

    private String key(String name) {
        return "q:" + sessionId + ":" + name;
    }

    private long activeCount() {
        Long n = redis.opsForZSet().zCard(key("active"));
        return n == null ? 0 : n;
    }

    private void enterUsers(int from, int to) {
        for (int u = from; u <= to; u++) {
            queue.enter(sessionId, u);
        }
    }

    /** 시계를 앞으로 돌리는 테스트에서 대기자들이 그 시각까지 계속 폴링한 것으로 만든다. */
    private void pollUntil(int from, int to, Instant at) {
        for (int u = from; u <= to; u++) {
            redis.opsForZSet().add(key("seen"), String.valueOf(u), at.toEpochMilli());
        }
    }

    private boolean isActive(long userId) {
        return redis.opsForZSet().score(key("active"), String.valueOf(userId)) != null;
    }

    @Test
    @DisplayName("[QUE-4] 초당 설정 인원만큼 앞 순번부터 입장시키고, 같은 초에 다시 돌아도 더 들이지 않는다")
    void admitsInOrderPerSecond() {
        putConf(-1000, 3);
        enterUsers(1, 8);
        Instant t0 = startOfSecond();

        assertThat(admission.admitAll(t0)).isEqualTo(3);
        assertThat(admission.admitAll(t0.plusMillis(300))).isZero();
        assertThat(isActive(1) && isActive(2) && isActive(3)).isTrue();
        assertThat(isActive(4)).isFalse();

        assertThat(admission.admitAll(t0.plusSeconds(1))).isEqualTo(3);
        assertThat(isActive(6)).isTrue();
        assertThat(isActive(7)).isFalse();
        assertThat(admission.admitAll(t0.plusSeconds(2))).isEqualTo(2);
        assertThat(redis.opsForZSet().zCard(key("waiting"))).isZero();
    }

    @Test
    @DisplayName("[RSV-12] 진입 시각과 첫 순번, 입장 시각이 사용자별로 남고 다시 들어와도 처음 값을 유지한다")
    void recordsEntryAndAdmissionTimes() {
        putConf(-1000, 2);
        enterUsers(1, 4);
        long afterEnter = System.currentTimeMillis();
        queue.enter(sessionId, 2);
        Instant t0 = startOfSecond();
        pollUntil(1, 4, t0);
        admission.admitAll(t0);

        var records = repository.entryRecords(sessionId);
        assertThat(records).containsOnlyKeys(1L, 2L, 3L, 4L);
        assertThat(records.get(1L).initialPosition()).isEqualTo(1);
        assertThat(records.get(4L).initialPosition()).isEqualTo(4);
        assertThat(records.get(2L).enteredAtMs()).isLessThanOrEqualTo(afterEnter);
        assertThat(records.get(1L).admittedAtMs()).isEqualTo(t0.toEpochMilli());
        assertThat(records.get(2L).admittedAtMs()).isEqualTo(t0.toEpochMilli());
        assertThat(records.get(3L).admittedAtMs()).isNull();
    }

    @Test
    @DisplayName("[QUE-4] 활성 수가 상한에 닿으면 더 들이지 않는다")
    void neverExceedsMaxActive() {
        putConf(-1000, 50, 120);
        enterUsers(1, 400);
        Instant t0 = startOfSecond();

        for (int s = 0; s < 6; s++) {
            admission.admitAll(t0.plusSeconds(s));
            assertThat(activeCount()).isLessThanOrEqualTo(120);
        }
        assertThat(activeCount()).isEqualTo(120);
        assertThat(redis.opsForZSet().zCard(key("waiting"))).isEqualTo(280);
    }

    @Test
    @DisplayName("[QUE-4] 같은 초에 여러 인스턴스가 동시에 돌아도 그 초의 입장은 한 번이다")
    void sameSecondRunsOnce() throws Exception {
        putConf(-1000, 10, 10_000);
        enterUsers(1, 300);
        // 인스턴스마다 AdmissionService가 따로 돈다고 보고, 같은 초를 스레드 16개가 동시에 처리한다
        List<AdmissionService> instances = new ArrayList<>();
        for (int i = 0; i < 16; i++) {
            instances.add(new AdmissionService(repository, properties, new SimpleMeterRegistry()));
        }
        Instant t0 = startOfSecond();
        for (int second = 0; second < 5; second++) {
            Instant now = t0.plusSeconds(second);
            long admitted = parallel(instances, a -> a.admitAll(now));
            assertThat(admitted).as("%d번째 초", second).isEqualTo(10);
        }
        assertThat(activeCount()).isEqualTo(50);
    }

    @Test
    @DisplayName("[QUE-4] 초가 다른 입장 처리가 동시에 겹쳐도 활성 수는 상한을 넘지 않는다")
    void concurrentTicksRespectMax() throws Exception {
        putConf(-1000, 50, 100);
        enterUsers(1, 1000);
        Instant t0 = startOfSecond();
        pollUntil(1, 1000, t0.plusSeconds(40));
        List<Integer> seconds = new ArrayList<>();
        for (int s = 0; s < 40; s++) {
            seconds.add(s);
        }
        parallel(seconds, s -> admission.admitAll(t0.plusSeconds(s)));
        assertThat(activeCount()).isEqualTo(100);
        assertThat(redis.opsForZSet().zCard(key("waiting"))).isEqualTo(900);
    }

    @Test
    @DisplayName("[QUE-5, QUE-6] 입장 토큰 만료 시각이 지나면 활성에서 빠지고 그 자리에 다음 대기자가 들어온다")
    void expiredActiveFreesSlot() {
        putConf(-1000, 10, 2);
        enterUsers(1, 4);
        Instant t0 = startOfSecond();
        admission.admitAll(t0);
        assertThat(isActive(1) && isActive(2)).isTrue();

        // 만료 1초 전까지는 자리가 차 있다(둘 다 계속 활동 중이라 회수 대상이 아니다)
        Instant beforeExpiry = t0.plus(properties.entryTtl()).minusSeconds(1);
        redis.opsForZSet()
                .add(key("activity"), "1", beforeExpiry.minusSeconds(10).toEpochMilli());
        redis.opsForZSet()
                .add(key("activity"), "2", beforeExpiry.minusSeconds(10).toEpochMilli());
        admission.admitAll(t0.plus(properties.entryTtl()).minusSeconds(1));
        assertThat(isActive(3)).isFalse();

        pollUntil(3, 4, t0.plus(properties.entryTtl()).plusSeconds(1));
        admission.admitAll(t0.plus(properties.entryTtl()).plusSeconds(1));
        assertThat(isActive(1)).isFalse();
        assertThat(isActive(3) && isActive(4)).isTrue();
    }

    @Test
    @DisplayName("[QUE-6] 폴링이 60초 넘게 없는 대기자는 제거되고 활성 목록은 정리되며, 최근에 폴링한 사람은 남는다")
    void removesStaleWaiters() {
        putConf(-1000, 1, 300);
        enterUsers(1, 3);
        Instant t0 = startOfSecond();
        long nowMs = t0.toEpochMilli();
        // 1번은 61초 전, 2번은 59초 전에 마지막으로 폴링했다
        redis.opsForZSet().add(key("seen"), "1", nowMs - 61_000);
        redis.opsForZSet().add(key("seen"), "2", nowMs - 59_000);
        redis.opsForZSet().add(key("seen"), "3", nowMs);

        assertThat(admission.removeStale(t0)).isEqualTo(1);
        assertThat(redis.opsForZSet().score(key("waiting"), "1")).isNull();
        assertThat(redis.opsForZSet().score(key("seen"), "1")).isNull();
        assertThat(redis.opsForZSet().score(key("waiting"), "2")).isNotNull();
        // 2번이 입장 순서가 되기 전에 다시 폴링한다
        redis.opsForZSet().add(key("seen"), "2", nowMs - 5_000);

        // 빠진 사람이 앞자리를 잡고 있지 않으므로 다음 입장은 2번이다
        admission.admitAll(t0);
        assertThat(isActive(2)).isTrue();
        assertThat(isActive(1)).isFalse();

        // 시간이 더 지나면 폴링하지 않은 3번까지 빠진다. 입장한 2번은 대기 정리 대상이 아니다
        assertThat(admission.removeStale(t0.plusSeconds(61))).isEqualTo(1);
        assertThat(isActive(2)).isTrue();
    }

    @Test
    @DisplayName("[QUE-4] 입장 순서가 됐을 때 폴링이 15초 넘게 끊긴 사람은 입장시키지 않고 지운 뒤 다음 사람으로 채운다")
    void skipsWaitersWhoStoppedPolling() {
        putConf(-1000, 3);
        enterUsers(1, 6);
        Instant t0 = startOfSecond();
        long nowMs = t0.toEpochMilli();
        redis.opsForZSet().add(key("seen"), "1", nowMs - 16_000);
        redis.opsForZSet().add(key("seen"), "2", nowMs - 20_000);
        redis.opsForZSet().add(key("seen"), "3", nowMs - 14_000);

        assertThat(admission.admitAll(t0)).isEqualTo(3);
        assertThat(isActive(1) || isActive(2)).isFalse();
        assertThat(isActive(3) && isActive(4) && isActive(5)).isTrue();
        assertThat(redis.opsForZSet().score(key("waiting"), "1")).isNull();
        assertThat(redis.opsForZSet().score(key("seen"), "2")).isNull();
        assertThat(redis.opsForZSet().zCard(key("waiting"))).isEqualTo(1);
    }

    @Test
    @DisplayName("[QUE-4] 대기자 모두 폴링이 끊겼으면 아무도 입장시키지 않고 대기열만 비운다")
    void allStaleWaiters() {
        putConf(-1000, 5);
        enterUsers(1, 3);
        Instant t0 = startOfSecond();
        for (int u = 1; u <= 3; u++) {
            redis.opsForZSet().add(key("seen"), String.valueOf(u), t0.toEpochMilli() - 30_000);
        }
        assertThat(admission.admitAll(t0)).isZero();
        assertThat(activeCount()).isZero();
        assertThat(redis.opsForZSet().zCard(key("waiting"))).isZero();
    }

    @Test
    @DisplayName("[QUE-6] 입장한 뒤의 대기 포기는 활성 수를 바꾸지 않는다(토큰은 회수할 수 없다)")
    void leaveAfterAdmittedKeepsSlot() {
        putConf(-1000, 10, 1);
        enterUsers(1, 2);
        Instant t0 = startOfSecond();
        admission.admitAll(t0);

        queue.leave(sessionId, 1);
        queue.leave(sessionId, 1);
        assertThat(activeCount()).isEqualTo(1);
        assertThat(isActive(1)).isTrue();

        admission.admitAll(t0.plusSeconds(1));
        assertThat(isActive(2)).isFalse();
    }

    @Test
    @DisplayName("[QUE-4] 폴링이 끊긴 대기자를 한 틱에 지우는 수는 상한까지고, 상한에 닿으면 그 틱은 멈춘다")
    void dropLimitStopsTick() {
        putConf(-1000, 2);
        enterUsers(1, 10);
        Instant t0 = startOfSecond();
        pollUntil(1, 10, t0.minusSeconds(60));
        AdmissionService limited = new AdmissionService(
                repository,
                new QueueProperties(
                        properties.zone(),
                        properties.entryTtl(),
                        properties.staleAfter(),
                        Duration.ofSeconds(15),
                        3,
                        Duration.ofSeconds(10),
                        properties.redisCircuitFailures(),
                        properties.idleReclaimAfter()),
                new SimpleMeterRegistry());

        // 2명씩 꺼내 지우므로 2, 4명째에 상한 3을 넘어 멈춘다. 나머지 6명은 다음 틱이 맡는다
        assertThat(limited.admitAll(t0)).isZero();
        assertThat(redis.opsForZSet().zCard(key("waiting"))).isEqualTo(6);
        assertThat(activeCount()).isZero();
    }

    @Test
    @DisplayName("[QUE-5] 활동이 없는 입장자는 회수되고 그 자리를 대기자가 채우며, 동시 활성은 상한을 넘지 않는다")
    void reclaimsIdleActiveUsers() {
        putConf(-1000, 10, 4);
        enterUsers(1, 8);
        Instant t0 = startOfSecond();
        pollUntil(1, 8, t0.plusSeconds(600));
        assertThat(admission.admitAll(t0)).isEqualTo(4);
        assertThat(activeCount()).isEqualTo(4);

        // 1번만 활동(gateway가 남기는 값과 같은 키·단위)을 이어 간다. 6분 뒤 나머지 셋이 회수되고 대기자 셋이 들어온다
        Instant later = t0.plusSeconds(361);
        redis.opsForZSet().add(key("activity"), "1", later.minusSeconds(10).toEpochMilli());
        assertThat(admission.admitAll(later)).isEqualTo(3);
        assertThat(activeCount()).isEqualTo(4);
        assertThat(isActive(1)).isTrue();
        assertThat(isActive(2) || isActive(3) || isActive(4)).isFalse();
        assertThat(isActive(5) && isActive(6) && isActive(7)).isTrue();
    }

    @Test
    @DisplayName("[QUE-5] 회수 시간 30초 설정에서 회수 건수가 카운터에 남고 다음 입장 수와 일치한다")
    void reclaimedCountMatchesNextAdmission() {
        putConf(-1000, 10, 4);
        enterUsers(1, 8);
        Instant t0 = startOfSecond();
        pollUntil(1, 8, t0.plusSeconds(600));
        SimpleMeterRegistry meters = new SimpleMeterRegistry();
        AdmissionService shortReclaim = new AdmissionService(
                repository,
                new QueueProperties(
                        properties.zone(),
                        properties.entryTtl(),
                        properties.staleAfter(),
                        properties.admitStaleAfter(),
                        properties.admitDropLimit(),
                        properties.soldOutPollAfter(),
                        properties.redisCircuitFailures(),
                        Duration.ofSeconds(30)),
                meters);
        assertThat(shortReclaim.admitAll(t0)).isEqualTo(4);
        assertThat(meters.get("queue.admission.reclaimed").counter().count()).isZero();

        // 1번만 활동을 이어 가면 31초 뒤 나머지 셋이 회수되고, 같은 틱에 대기자 셋이 들어온다
        Instant later = t0.plusSeconds(31);
        redis.opsForZSet().add(key("activity"), "1", later.minusSeconds(5).toEpochMilli());
        assertThat(shortReclaim.admitAll(later)).isEqualTo(3);
        assertThat(meters.get("queue.admission.reclaimed").counter().count()).isEqualTo(3.0);

        // 회수할 것이 없는 다음 틱에는 카운터가 늘지 않는다
        shortReclaim.admitAll(later.plusSeconds(1));
        assertThat(meters.get("queue.admission.reclaimed").counter().count()).isEqualTo(3.0);
    }

    @Test
    @DisplayName("[QUE-5] 회수 시간 안에 활동한 입장자(결제 중)는 회수하지 않는다")
    void keepsRecentlyActiveUsers() {
        putConf(-1000, 10, 2);
        enterUsers(1, 4);
        Instant t0 = startOfSecond();
        pollUntil(1, 4, t0.plusSeconds(600));
        admission.admitAll(t0);

        Instant later = t0.plusSeconds(350);
        assertThat(admission.admitAll(later)).isZero();
        assertThat(isActive(1) && isActive(2)).isTrue();
    }

    @Test
    @DisplayName("[QUE-5] 기록 간격 안에서 한 점유는 점유 TTL이 끝나기 전까지 회수되지 않고, 그 뒤 회수 시간이 지나면 회수된다")
    void holdInsideRecordIntervalIsNotReclaimedBeforeItExpires() {
        putConf(-1000, 10, 1);
        enterUsers(1, 2);
        Instant t0 = startOfSecond();
        pollUntil(1, 2, t0.plusSeconds(900));
        admission.admitAll(t0);
        // 마지막 활동 기록은 t0. 기록 간격(30초) 안인 t0+29초의 점유는 기록되지 않고, 이 점유는 t0+329초(점유 TTL 5분)에 끝난다
        assertThat(admission.admitAll(t0.plusSeconds(329))).isZero();
        assertThat(isActive(1)).isTrue();
        assertThat(admission.admitAll(t0.plusSeconds(361))).isEqualTo(1);
        assertThat(isActive(1)).isFalse();
    }

    @Test
    @DisplayName("[QUE-5] 만료된 입장자가 만 명 쌓여 있어도 입장 처리가 실패하지 않고 활성 목록을 비운다")
    void manyExpiredActiveUsers() {
        putConf(-1000, 10, 5);
        Instant t0 = startOfSecond();
        for (int u = 1000; u < 11000; u++) {
            redis.opsForZSet()
                    .add(key("active"), String.valueOf(u), t0.minusSeconds(60).toEpochMilli());
            redis.opsForZSet()
                    .add(
                            key("activity"),
                            String.valueOf(u),
                            t0.minusSeconds(900).toEpochMilli());
        }
        enterUsers(1, 3);
        pollUntil(1, 3, t0.plusSeconds(10));

        assertThat(admission.admitAll(t0)).isEqualTo(3);
        assertThat(activeCount()).isEqualTo(3);
        // 만료자의 activity도 같은 틱에 지워지고 입장한 3명의 기록만 남는다
        assertThat(redis.opsForZSet().zCard(key("activity"))).isEqualTo(3);
    }

    @Test
    @DisplayName("[QUE-5] 회수 시간이 0이면 회수하지 않는다")
    void reclaimDisabled() {
        putConf(-1000, 10, 2);
        enterUsers(1, 4);
        Instant t0 = startOfSecond();
        pollUntil(1, 4, t0.plusSeconds(600));
        admission.admitAll(t0);
        AdmissionService off = new AdmissionService(
                repository,
                new QueueProperties(
                        properties.zone(),
                        properties.entryTtl(),
                        properties.staleAfter(),
                        properties.admitStaleAfter(),
                        properties.admitDropLimit(),
                        properties.soldOutPollAfter(),
                        properties.redisCircuitFailures(),
                        Duration.ZERO),
                new SimpleMeterRegistry());

        assertThat(off.admitAll(t0.plusSeconds(400))).isZero();
        assertThat(isActive(1) && isActive(2)).isTrue();
    }

    @Test
    @DisplayName("[QUE-6] 대기 포기는 대기열에서 바로 빠지고, 없는 사용자에게 다시 해도 오류가 없다")
    void leave() {
        putConf(-1000, 1);
        enterUsers(1, 2);
        queue.leave(sessionId, 1);
        queue.leave(sessionId, 1);
        assertThat(queue.status(sessionId, 1).status()).isEqualTo("EXPIRED");
        assertThat(queue.status(sessionId, 2).ahead()).isZero();
    }

    @Test
    @DisplayName("[QUE-4, QUE-6] 시각을 넘기지 않으면 Redis TIME으로 입장 처리와 이탈 정리를 한다")
    void usesRedisTimeWithoutInjectedClock() {
        putConf(-1000, 3);
        enterUsers(1, 5);

        assertThat(admission.admitAll()).isEqualTo(3);
        assertThat(isActive(1) && isActive(3)).isTrue();
        assertThat(redis.keys(key("tick:*"))).hasSize(1);

        // Redis와 같은 호스트의 시계로 90초·40초 전 폴링을 만든다. 경계(60초)에서 떨어뜨려 부하로 시각이 밀려도 결과가 같다
        long now = System.currentTimeMillis();
        redis.opsForZSet().add(key("seen"), "4", now - 90_000);
        redis.opsForZSet().add(key("seen"), "5", now - 40_000);
        assertThat(admission.removeStale()).isEqualTo(1);
        assertThat(redis.opsForZSet().score(key("waiting"), "4")).isNull();
        assertThat(redis.opsForZSet().score(key("waiting"), "5")).isNotNull();
    }

    @Test
    @DisplayName("[QUE-5] 입장하면 sub, sid, exp를 담은 HS256 토큰을 받고 만료는 활성 만료 시각과 같다")
    void issuesEntryToken() {
        putConf(-1000, 5);
        enterUsers(7, 7);
        admission.admitAll(startOfSecond());

        QueueStatusResponse admitted = queue.status(sessionId, 7);
        assertThat(admitted.status()).isEqualTo("ADMITTED");
        Jwt jwt = decoder(ENTRY_SECRET).decode(admitted.entryToken());
        assertThat(jwt.getSubject()).isEqualTo("7");
        assertThat(jwt.getClaimAsString("sid")).isEqualTo(String.valueOf(sessionId));
        double expMs = redis.opsForZSet().score(key("active"), "7");
        assertThat(jwt.getExpiresAt().toEpochMilli()).isEqualTo(((long) expMs / 1000) * 1000);
        assertThat(Duration.between(Instant.now(), jwt.getExpiresAt()))
                .isBetween(Duration.ofMinutes(9).plusSeconds(55), Duration.ofMinutes(10));

        // 다시 조회해도 같은 입장이고 같은 만료다
        assertThat(decoder(ENTRY_SECRET)
                        .decode(queue.status(sessionId, 7).entryToken())
                        .getExpiresAt())
                .isEqualTo(jwt.getExpiresAt());
    }

    @Test
    @DisplayName("[QUE-5] 다른 키로 검증하면 입장 토큰은 거부된다")
    void tokenIsBoundToKey() {
        putConf(-1000, 5);
        enterUsers(7, 7);
        admission.admitAll(startOfSecond());
        String token = queue.status(sessionId, 7).entryToken();
        org.assertj.core.api.Assertions.assertThatThrownBy(
                        () -> decoder("another-secret-0123456789abcdef-xxxx").decode(token))
                .isInstanceOf(org.springframework.security.oauth2.jwt.JwtException.class);
    }

    @Test
    @DisplayName("[QUE-4] 판매 중이 아닌 회차는 입장 처리 대상에서 빠진다")
    void suspendedSessionIsNotAdmitted() {
        putConf(-1000, 5);
        enterUsers(1, 3);
        redis.opsForSet().remove("q:open", String.valueOf(sessionId));
        assertThat(admission.admitAll(startOfSecond())).isZero();
        assertThat(activeCount()).isZero();
    }

    /** 초 경계에 걸려 같은 초 판정이 흔들리지 않도록 초의 시작으로 맞춘다. */
    private static Instant startOfSecond() {
        return Instant.now().truncatedTo(java.time.temporal.ChronoUnit.SECONDS);
    }

    private static NimbusJwtDecoder decoder(String secret) {
        return NimbusJwtDecoder.withSecretKey(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"))
                .macAlgorithm(MacAlgorithm.HS256)
                .build();
    }

    private static <T> long parallel(List<T> items, java.util.function.ToLongFunction<T> task) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(items.size());
        try {
            CountDownLatch start = new CountDownLatch(1);
            List<Future<Long>> futures = new ArrayList<>();
            for (T item : items) {
                futures.add(pool.submit(() -> {
                    start.await();
                    return task.applyAsLong(item);
                }));
            }
            start.countDown();
            long total = 0;
            for (Future<Long> f : futures) {
                total += f.get();
            }
            return total;
        } finally {
            pool.shutdownNow();
        }
    }
}
