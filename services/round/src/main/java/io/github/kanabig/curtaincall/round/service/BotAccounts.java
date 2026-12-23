package io.github.kanabig.curtaincall.round.service;

import io.github.kanabig.curtaincall.round.client.ApiResponse;
import io.github.kanabig.curtaincall.round.client.GatewayClient;
import io.github.kanabig.curtaincall.round.config.RoundProperties;
import io.github.kanabig.curtaincall.round.repository.ResultRepository;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Map;
import java.util.OptionalLong;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * 봇 계정 풀. {@code bot-{n}@practice.local}로 가입해 연습마다 같은 계정을 다시 쓴다. 비밀번호는 저장소에도 DB에도 두지 않고 관리자 비밀번호로 계정마다 계산한다. 그래서
 * round을 다시 띄워도 같은 계정으로 로그인된다. 관리자 비밀번호를 바꿔 로그인이 안 되면 다른 이메일로 새 계정을 만든다.
 */
@Service
public class BotAccounts {

    private static final Logger log = LoggerFactory.getLogger(BotAccounts.class);
    private static final String INTERRUPTED = "INTERRUPTED";
    private static final String DOMAIN = "@practice.local";
    /** 만료 직전 토큰을 쓰지 않도록 남겨 두는 여유. */
    private static final long REFRESH_MARGIN_SECONDS = 120;

    private final GatewayClient gateway;
    private final Clock clock;
    private final ResultRepository results;
    private final byte[] key;
    private final Map<Integer, Account> accounts = new ConcurrentHashMap<>();
    /**
     * 봇마다 따로 잠근다. compute 안에서 로그인하면 JDK 21에서 가상 스레드가 캐리어를 붙들고 기다려, 캐리어 수(CPU 수)만큼의 봇이 동시에 준비되면 응답을 처리할 스레드가 없어 멈춘다.
     */
    private final Map<Integer, ReentrantLock> locks = new ConcurrentHashMap<>();
    /** user_id를 아직 남기지 못한 봇. 캐시한 토큰을 다시 쓸 때 기록을 다시 시도한다. */
    private final Set<Integer> unrecorded = ConcurrentHashMap.newKeySet();

    public BotAccounts(GatewayClient gateway, RoundProperties properties, Clock clock, ResultRepository results) {
        this.gateway = gateway;
        this.clock = clock;
        this.results = results;
        this.key = (properties.adminPassword().isBlank() ? "round" : properties.adminPassword())
                .getBytes(StandardCharsets.UTF_8);
    }

    record Account(String token, Instant expiresAt) {
        boolean usable(Instant now) {
            return expiresAt.minusSeconds(REFRESH_MARGIN_SECONDS).isAfter(now);
        }
    }

    /** n번 봇의 access token. 준비하지 못하면 null. 같은 봇을 동시에 준비하지 않는다. */
    public String tokenFor(int n) {
        Account cached = accounts.get(n);
        if (cached != null && cached.usable(clock.instant())) {
            return reuse(n, cached);
        }
        ReentrantLock lock = locks.computeIfAbsent(n, k -> new ReentrantLock());
        lock.lock();
        try {
            Account old = accounts.get(n);
            if (old != null && old.usable(clock.instant())) {
                return reuse(n, old);
            }
            Account fresh = prepare(n);
            if (fresh == null) {
                accounts.remove(n);
                return null;
            }
            accounts.put(n, fresh);
            rememberBot(n, fresh.token());
            return fresh.token();
        } finally {
            lock.unlock();
        }
    }

    private String reuse(int n, Account account) {
        if (unrecorded.contains(n)) {
            rememberBot(n, account.token());
        }
        return account.token();
    }

    /** 1번부터 {@code upTo}번까지 토큰이 준비된 봇 수. */
    public int preparedCount(int upTo) {
        Instant now = clock.instant();
        int count = 0;
        for (int n = 1; n <= upTo; n++) {
            Account account = accounts.get(n);
            if (account != null && account.usable(now)) {
                count++;
            }
        }
        return count;
    }

    /** 결과 집계가 사용자와 봇을 가르도록 봇의 user_id를 남긴다. 기록하지 못해도 봇은 계속 쓴다. */
    private void rememberBot(int n, String token) {
        OptionalLong userId = TokenSubject.of(token);
        if (userId.isEmpty()) {
            log.warn("봇 {} 토큰에서 사용자 ID를 읽지 못했다", n);
            return;
        }
        try {
            results.recordBot(userId.getAsLong(), n);
            unrecorded.remove(n);
        } catch (RuntimeException e) {
            unrecorded.add(n);
            log.warn("봇 {} 기록 실패 {}", n, e.toString());
        }
    }

    private Account prepare(int n) {
        String email = "bot-" + n + DOMAIN;
        Account account = loginOrSignUp(email, n);
        if (account == null && !Thread.currentThread().isInterrupted()) {
            // 같은 이메일이 다른 비밀번호로 이미 있다
            account = loginOrSignUp("bot-" + n + "-" + hmac("key-id").substring(0, 8) + DOMAIN, n);
        }
        return account;
    }

    private Account loginOrSignUp(String email, int n) {
        String password = passwordFor(email);
        ApiResponse login = gateway.login(email, password);
        if (login.is(INTERRUPTED)) {
            return stopped(email);
        }
        if (login.status() == 401 && login.is("INVALID_CREDENTIALS")) {
            ApiResponse signUp = gateway.signUp(email, password, "봇 " + n);
            if (signUp.is(INTERRUPTED)) {
                return stopped(email);
            }
            if (signUp.status() == 201 || signUp.status() == 409 && signUp.is("EMAIL_DUPLICATED")) {
                login = gateway.login(email, password);
                if (login.is(INTERRUPTED)) {
                    return stopped(email);
                }
            } else {
                log.warn("봇 가입 실패 {}: {} {}", email, signUp.status(), signUp.code());
                return null;
            }
        }
        if (!login.ok()) {
            if (!login.is("INVALID_CREDENTIALS")) {
                log.warn("봇 로그인 실패 {}: {} {}", email, login.status(), login.code());
            }
            return null;
        }
        long expiresIn = login.body().path("expiresIn").asLong(1800);
        return new Account(login.text("accessToken"), clock.instant().plusSeconds(expiresIn));
    }

    /** 라운드 종료로 스레드가 인터럽트돼 호출이 끊겼다. 로그인이 실패한 것이 아니므로 WARN으로 남기지 않는다. 인터럽트 플래그는 GatewayClient가 이미 되돌려 놓았다. */
    private Account stopped(String email) {
        log.debug("봇 로그인 중단 {} (종료 중)", email);
        return null;
    }

    private String passwordFor(String email) {
        return "Pw1!" + hmac(email).substring(0, 28);
    }

    private String hmac(String message) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key, "HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal(message.getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }
}
