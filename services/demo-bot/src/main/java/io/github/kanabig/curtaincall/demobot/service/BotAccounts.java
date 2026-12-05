package io.github.kanabig.curtaincall.demobot.service;

import io.github.kanabig.curtaincall.demobot.client.ApiResponse;
import io.github.kanabig.curtaincall.demobot.client.GatewayClient;
import io.github.kanabig.curtaincall.demobot.config.DemoBotProperties;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * 봇 계정 풀. {@code bot-{n}@practice.local}로 가입해 연습마다 같은 계정을 다시 쓴다. 비밀번호는 저장소에도 DB에도 두지 않고 관리자 비밀번호로 계정마다 계산한다. 그래서
 * demo-bot을 다시 띄워도 같은 계정으로 로그인된다. 관리자 비밀번호를 바꿔 로그인이 안 되면 다른 이메일로 새 계정을 만든다.
 */
@Service
public class BotAccounts {

    private static final Logger log = LoggerFactory.getLogger(BotAccounts.class);
    private static final String DOMAIN = "@practice.local";
    /** 만료 직전 토큰을 쓰지 않도록 남겨 두는 여유. */
    private static final long REFRESH_MARGIN_SECONDS = 120;

    private final GatewayClient gateway;
    private final Clock clock;
    private final byte[] key;
    private final Map<Integer, Account> accounts = new ConcurrentHashMap<>();
    /**
     * 봇마다 따로 잠근다. compute 안에서 로그인하면 JDK 21에서 가상 스레드가 캐리어를 붙들고 기다려, 캐리어 수(CPU 수)만큼의 봇이 동시에 준비되면 응답을 처리할 스레드가 없어 멈춘다.
     */
    private final Map<Integer, ReentrantLock> locks = new ConcurrentHashMap<>();

    public BotAccounts(GatewayClient gateway, DemoBotProperties properties, Clock clock) {
        this.gateway = gateway;
        this.clock = clock;
        this.key = (properties.adminPassword().isBlank() ? "demo-bot" : properties.adminPassword())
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
            return cached.token();
        }
        ReentrantLock lock = locks.computeIfAbsent(n, k -> new ReentrantLock());
        lock.lock();
        try {
            Account old = accounts.get(n);
            if (old != null && old.usable(clock.instant())) {
                return old.token();
            }
            Account fresh = prepare(n);
            if (fresh == null) {
                accounts.remove(n);
                return null;
            }
            accounts.put(n, fresh);
            return fresh.token();
        } finally {
            lock.unlock();
        }
    }

    private Account prepare(int n) {
        String email = "bot-" + n + DOMAIN;
        Account account = loginOrSignUp(email, n);
        if (account == null) {
            // 같은 이메일이 다른 비밀번호로 이미 있다
            account = loginOrSignUp("bot-" + n + "-" + hmac("key-id").substring(0, 8) + DOMAIN, n);
        }
        return account;
    }

    private Account loginOrSignUp(String email, int n) {
        String password = passwordFor(email);
        ApiResponse login = gateway.login(email, password);
        if (login.status() == 401 && login.is("INVALID_CREDENTIALS")) {
            ApiResponse signUp = gateway.signUp(email, password, "봇 " + n);
            if (signUp.status() == 201 || signUp.status() == 409 && signUp.is("EMAIL_DUPLICATED")) {
                login = gateway.login(email, password);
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
