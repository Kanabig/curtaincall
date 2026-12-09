package io.github.kanabig.curtaincall.round.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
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
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

class BotAccountsTests {

    private final GatewayClient gateway = mock(GatewayClient.class);
    private final RoundProperties properties = mock(RoundProperties.class);
    private final Logger logger = (Logger) LoggerFactory.getLogger(BotAccounts.class);
    private final ListAppender<ILoggingEvent> appender = new ListAppender<>();
    private BotAccounts accounts;

    @BeforeEach
    void setUp() {
        when(properties.adminPassword()).thenReturn("pw");
        accounts = new BotAccounts(gateway, properties, Clock.systemUTC(), mock(ResultRepository.class));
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
    @DisplayName("종료로 로그인 호출이 인터럽트돼도 WARN을 남기지 않고 다른 이메일로 다시 시도하지 않는다")
    void interruptedLoginIsNotWarned() {
        when(gateway.login(any(), any())).thenAnswer(invocation -> {
            Thread.currentThread().interrupt();
            return new ApiResponse(0, "INTERRUPTED", null, 0);
        });

        assertThat(accounts.tokenFor(0)).isNull();

        assertThat(warns()).isZero();
        assertThat(Thread.currentThread().isInterrupted()).isTrue();
        verify(gateway, org.mockito.Mockito.times(1)).login(any(), any());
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
