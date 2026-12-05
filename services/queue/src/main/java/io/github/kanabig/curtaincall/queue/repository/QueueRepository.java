package io.github.kanabig.curtaincall.queue.repository;

import io.github.kanabig.curtaincall.queue.dto.EntryRecord;
import io.github.kanabig.curtaincall.queue.repository.EntryResult.Kind;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Repository;

/** 대기열 Redis 접근. 여러 키를 건드리는 동작은 모두 Lua 하나로 원자 처리한다. */
@Repository
public class QueueRepository {

    private final StringRedisTemplate redis;
    private final DefaultRedisScript<List> enterScript;
    private final DefaultRedisScript<List> statusScript;
    private final DefaultRedisScript<Long> applyConfScript;
    private final DefaultRedisScript<List> admitScript;
    private final DefaultRedisScript<Long> removeStaleScript;
    private final DefaultRedisScript<Long> applyAvailabilityScript;

    public QueueRepository(
            StringRedisTemplate redis,
            DefaultRedisScript<List> enterScript,
            DefaultRedisScript<List> statusScript,
            DefaultRedisScript<Long> applyConfScript,
            DefaultRedisScript<List> admitScript,
            DefaultRedisScript<Long> removeStaleScript,
            DefaultRedisScript<Long> applyAvailabilityScript) {
        this.redis = redis;
        this.enterScript = enterScript;
        this.statusScript = statusScript;
        this.applyConfScript = applyConfScript;
        this.admitScript = admitScript;
        this.removeStaleScript = removeStaleScript;
        this.applyAvailabilityScript = applyAvailabilityScript;
    }

    /** Redis가 응답하는지 확인한다. 서킷이 열린 동안 복구 확인에 쓴다. */
    public void ping() {
        redis.execute((org.springframework.data.redis.core.RedisCallback<String>) connection -> connection.ping());
    }

    /** 판매 중인 회차 ID. */
    public Set<Long> openSessions() {
        Set<String> ids = redis.opsForSet().members(QueueKeys.OPEN);
        if (ids == null) {
            return Set.of();
        }
        return ids.stream().map(Long::valueOf).collect(Collectors.toSet());
    }

    /**
     * 회차 하나의 입장 처리. 같은 초에는 인스턴스가 몇 개든 한 번만 실행된다. {@code nowMs}가 null이면 Redis TIME을 쓴다(운영). 값을 주는 것은 시계를 주입하는
     * 테스트용이다.
     */
    public AdmitResult admit(
            long sessionId, Long nowMs, long entryTtlMs, long admitStaleMs, int dropLimit, long idleReclaimMs) {
        List<?> r = redis.execute(
                admitScript,
                List.of(
                        QueueKeys.conf(sessionId),
                        QueueKeys.waiting(sessionId),
                        QueueKeys.seen(sessionId),
                        QueueKeys.active(sessionId),
                        QueueKeys.activity(sessionId),
                        QueueKeys.log(sessionId)),
                nowMs == null ? "" : String.valueOf(nowMs),
                String.valueOf(entryTtlMs),
                QueueKeys.tickPrefix(sessionId),
                String.valueOf(admitStaleMs),
                String.valueOf(dropLimit),
                String.valueOf(idleReclaimMs));
        if (r == null || r.isEmpty() || ((Number) r.get(0)).longValue() != 1) {
            return AdmitResult.SKIPPED;
        }
        return new AdmitResult(
                true,
                ((Number) r.get(1)).longValue(),
                ((Number) r.get(2)).longValue(),
                ((Number) r.get(3)).longValue(),
                ((Number) r.get(4)).longValue());
    }

    /** 마지막 폴링이 {@code staleAfterMs}보다 오래된 대기자를 지운다. 한 번에 {@code limit}명까지. {@code nowMs}가 null이면 Redis TIME. */
    public long removeStale(long sessionId, Long nowMs, long staleAfterMs, int limit) {
        Long removed = redis.execute(
                removeStaleScript,
                List.of(QueueKeys.seen(sessionId), QueueKeys.waiting(sessionId)),
                String.valueOf(limit),
                String.valueOf(staleAfterMs),
                nowMs == null ? "" : String.valueOf(nowMs));
        return removed == null ? 0 : removed;
    }

    /** 대기 포기. 대기 중일 때만 뺀다. 입장한 사용자는 건드리지 않는다(토큰은 무상태라 회수할 수 없어 활성 수에서만 빼면 상한이 느슨해진다). */
    public void leave(long sessionId, long userId) {
        String user = String.valueOf(userId);
        redis.opsForZSet().remove(QueueKeys.waiting(sessionId), user);
        redis.opsForZSet().remove(QueueKeys.seen(sessionId), user);
    }

    /** 예매를 마친 사용자를 활성 목록에서 뺀다. 토큰 자체는 만료까지 유효하다. */
    public void removeActive(long sessionId, long userId) {
        redis.opsForZSet().remove(QueueKeys.active(sessionId), String.valueOf(userId));
        redis.opsForZSet().remove(QueueKeys.activity(sessionId), String.valueOf(userId));
    }

    public EntryResult enter(long sessionId, long userId) {
        List<?> r = redis.execute(
                enterScript,
                List.of(
                        QueueKeys.conf(sessionId),
                        QueueKeys.waiting(sessionId),
                        QueueKeys.seen(sessionId),
                        QueueKeys.seq(sessionId),
                        QueueKeys.active(sessionId),
                        QueueKeys.log(sessionId)),
                String.valueOf(userId));
        return parse(r);
    }

    public EntryResult status(long sessionId, long userId) {
        List<?> r = redis.execute(
                statusScript,
                List.of(
                        QueueKeys.conf(sessionId),
                        QueueKeys.waiting(sessionId),
                        QueueKeys.seen(sessionId),
                        QueueKeys.active(sessionId)),
                String.valueOf(userId));
        return parse(r);
    }

    /** 회차의 사용자별 진입·입장 기록. 진입 순서 없이 사용자 ID별로 모아 준다. */
    public java.util.Map<Long, EntryRecord> entryRecords(long sessionId) {
        java.util.Map<Object, Object> raw = redis.opsForHash().entries(QueueKeys.log(sessionId));
        java.util.Map<Long, EntryRecord> records = new java.util.TreeMap<>();
        raw.forEach((field, value) -> {
            String[] parts = ((String) field).split(":");
            long userId = Long.parseLong(parts[0]);
            long v = Long.parseLong((String) value);
            EntryRecord cur = records.getOrDefault(userId, new EntryRecord(userId, null, null, null));
            records.put(
                    userId,
                    switch (parts[1]) {
                        case "in" -> new EntryRecord(userId, v, cur.initialPosition(), cur.admittedAtMs());
                        case "rank" -> new EntryRecord(userId, cur.enteredAtMs(), v + 1, cur.admittedAtMs());
                        default -> new EntryRecord(userId, cur.enteredAtMs(), cur.initialPosition(), v);
                    });
        });
        return records;
    }

    /** @return 반영했으면 true, 이미 반영한 것보다 오래된 이벤트라 버렸으면 false */
    public boolean applyConf(SessionConf conf) {
        long sid = conf.sessionId();
        Long applied = redis.execute(
                applyConfScript,
                List.of(
                        QueueKeys.conf(sid),
                        QueueKeys.OPEN,
                        QueueKeys.waiting(sid),
                        QueueKeys.seen(sid),
                        QueueKeys.seq(sid),
                        QueueKeys.active(sid),
                        QueueKeys.activity(sid),
                        QueueKeys.log(sid)),
                String.valueOf(sid),
                conf.type().name(),
                String.valueOf(conf.version()),
                String.valueOf(conf.saleOpenAtMs()),
                String.valueOf(conf.admissionPerSecond()),
                String.valueOf(conf.maxActiveUsers()));
        return applied != null && applied == 1L;
    }

    /** @return 반영했으면 true, 이미 반영한 것보다 오래됐거나 같은 version이라 버렸으면 false */
    public boolean applyAvailability(long sessionId, boolean soldOut, long version) {
        Long applied = redis.execute(
                applyAvailabilityScript,
                List.of(QueueKeys.conf(sessionId)),
                soldOut ? "1" : "0",
                String.valueOf(version));
        return applied != null && applied == 1L;
    }

    private static EntryResult parse(List<?> r) {
        if (r == null || r.isEmpty()) {
            throw new IllegalStateException("대기열 스크립트 응답이 비어 있다");
        }
        long code = ((Number) r.get(0)).longValue();
        if (code == 1) {
            return new EntryResult(
                    Kind.WAITING,
                    ((Number) r.get(1)).longValue(),
                    ((Number) r.get(2)).longValue(),
                    0,
                    r.size() > 3 && ((Number) r.get(3)).longValue() == 1);
        }
        if (code == 5) {
            return new EntryResult(
                    Kind.SOLD_OUT,
                    ((Number) r.get(1)).longValue(),
                    ((Number) r.get(2)).longValue(),
                    0,
                    r.size() > 3 && ((Number) r.get(3)).longValue() == 1);
        }
        if (code == 3) {
            return new EntryResult(Kind.ADMITTED, 0, 0, ((Number) r.get(1)).longValue(), false);
        }
        if (code == -2) {
            return new EntryResult(Kind.NOT_OPENED, 0, 0, ((Number) r.get(1)).longValue(), false);
        }
        if (code == -4) {
            return EntryResult.of(Kind.SOLD_OUT_REJECTED);
        }
        if (code == 4) {
            return EntryResult.of(Kind.NOT_IN_QUEUE);
        }
        if (code == -1) {
            return EntryResult.of(Kind.SESSION_NOT_FOUND);
        }
        if (code == -3) {
            return EntryResult.of(Kind.NOT_ON_SALE);
        }
        throw new IllegalStateException("알 수 없는 스크립트 응답: " + code);
    }
}
