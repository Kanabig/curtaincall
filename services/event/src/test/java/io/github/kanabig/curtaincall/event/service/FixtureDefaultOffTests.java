package io.github.kanabig.curtaincall.event.service;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.kanabig.curtaincall.event.EventIntegrationTest;
import io.github.kanabig.curtaincall.event.scheduler.FixtureBootstrap;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;

/** EVT-2: 기본 설정(bootstrap 미지정)에서는 기동 때 fixture를 적재하지 않는다. */
@SpringBootTest(properties = "curtaincall.kopis.scheduler.enabled=false")
class FixtureDefaultOffTests extends EventIntegrationTest {

    @Autowired
    ApplicationContext context;

    @Test
    @DisplayName("기본 설정으로 기동하면 적재 빈이 없고 공연이 DB에 들어가지 않는다")
    void doesNotLoadByDefault() {
        assertThat(context.getBeansOfType(FixtureBootstrap.class)).isEmpty();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM performance", Integer.class))
                .isZero();
    }
}
