package io.github.kanabig.curtaincall.round.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import io.github.kanabig.curtaincall.round.client.ApiResponse;
import io.github.kanabig.curtaincall.round.client.GatewayClient;
import io.github.kanabig.curtaincall.round.config.RoundProperties;
import io.github.kanabig.curtaincall.round.repository.ResultRepository;
import java.time.Clock;
import java.util.Base64;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.node.JsonNodeFactory;

class BotAccountsTests {

    private final GatewayClient gateway = mock(GatewayClient.class);
    private final RoundProperties properties = mock(RoundProperties.class);
    private final ResultRepository results = mock(ResultRepository.class);
    private final Logger logger = (Logger) LoggerFactory.getLogger(BotAccounts.class);
    private final ListAppender<ILoggingEvent> appender = new ListAppender<>();
    private BotAccounts accounts;

    @BeforeEach
    void setUp() {
        when(properties.adminPassword()).thenReturn("pw");
        accounts = new BotAccounts(gateway, properties, Clock.systemUTC(), results);
        appender.start();
        logger.addAppender(appender);
    }

    @AfterEach
    void tearDown() {
        logger.detachAppender(appender);
        Thread.interrupted();
    }

    private long warns() {
        return appender.list.stream()
                .filter(e -> e.getLevel().isGreaterOrEqual(Level.WARN))
                .count();
    }

    @Test
    @DisplayName("봇 기록에 실패하면 캐시한 토큰을 다시 쓸 때 기록하고, 성공한 뒤에는 다시 기록하지 않는다")
    void failedRecordIsRetriedOnCacheHit() {
        String payload = Base64.getUrlEncoder().withoutPadding().encodeToString("{\"sub\":\"7\"}".getBytes());
        String token = "h." + payload + ".s";
        when(gateway.login(any(), any()))
                .thenReturn(new ApiResponse(
                        200, null, JsonNodeFactory.instance.objectNode().put("accessToken", token), 0));
        doThrow(new IllegalStateException("db")).doNothing().when(results).recordBot(7L, 1);

        assertThat(accounts.tokenFor(1)).isEqualTo(token);
        assertThat(accounts.tokenFor(1)).isEqualTo(token);
        assertThat(accounts.tokenFor(1)).isEqualTo(token);

        verify(results, times(2)).recordBot(7L, 1);
        verify(gateway, times(1)).login(any(), any());
    }

    @Test
    @DisplayName("종료로 로그인 호출이 인터럽트돼도 WARN을 남기지 않고 다른 이메일로 다시 시도하지 않는다")
    void interruptedLoginIsNotWarned() {
        when(gateway.login(any(), any())).thenAnswer(invocation -> {
            Thread.currentThread().interrupt();
            return new ApiResponse(0, "INTERRUPTED", null, 0);
        });

        assertThat(accounts.tokenFor(0)).isNull();

        assertThat(warns()).isZero();
        assertThat(Thread.currentThread().isInterrupted()).isTrue();
        verify(gateway, times(1)).login(any(), any());
        verify(gateway, never()).signUp(any(), any(), any());
    }

    @Test
    @DisplayName("실제 로그인 실패(서버 오류)는 WARN으로 남는다")
    void realFailureIsWarned() {
        when(gateway.login(any(), any())).thenReturn(new ApiResponse(500, "INTERNAL_ERROR", null, 0));

        assertThat(accounts.tokenFor(0)).isNull();

        assertThat(warns()).isPositive();
    }

    @Test
    @DisplayName("연결 실패(IO_ERROR)도 WARN으로 남는다")
    void ioErrorIsWarned() {
        when(gateway.login(any(), any())).thenReturn(new ApiResponse(0, "IO_ERROR", null, 0));

        assertThat(accounts.tokenFor(0)).isNull();

        assertThat(warns()).isPositive();
    }
}
