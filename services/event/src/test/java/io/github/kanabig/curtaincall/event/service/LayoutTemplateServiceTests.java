package io.github.kanabig.curtaincall.event.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.kanabig.curtaincall.event.EventIntegrationTest;
import io.github.kanabig.curtaincall.event.config.LayoutProperties.Grade;
import io.github.kanabig.curtaincall.event.config.LayoutProperties.Template;
import io.github.kanabig.curtaincall.event.repository.HallSeatRepository;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

/** 설정의 좌석 템플릿 저장. 같은 정의는 몇 번을 기동해도 그대로고, 버전을 둔 채 바꾼 정의는 거절한다. */
@SpringBootTest
class LayoutTemplateServiceTests extends EventIntegrationTest {

    @Autowired
    LayoutTemplateService service;

    @Autowired
    HallSeatRepository repository;

    @Test
    @DisplayName("설정의 템플릿을 모두 만들고, 다시 기동해도 늘지 않는다")
    void createsConfiguredTemplates() {
        service.afterSingletonsInstantiated();
        service.afterSingletonsInstantiated();

        assertThat(repository.findSeatRows("SMALL@1"))
                .hasSize(70)
                .allSatisfy(s -> assertThat(s.grade()).isEqualTo("1층석"));
        assertThat(repository.findSeatRows("PERF10K@1")).hasSize(10_000).last().satisfies(s -> {
            assertThat(s.seatId()).isEqualTo(10_000);
            assertThat(s.spec().row()).isEqualTo("R100");
            assertThat(s.spec().number()).isEqualTo(100);
        });
        assertThat(repository.findSeatRows("MEDIUM@1")).hasSize(500);
        assertThat(repository.findSeatRows("LARGE@1")).hasSize(1_500);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM hall_seat", Integer.class))
                .isEqualTo(12_070);
    }

    @Test
    @DisplayName("버전을 그대로 두고 정의를 바꾸면 실패하고, 저장한 좌석은 그대로다")
    void changedDefinitionFails() {
        service.ensure(template("T@1", 70, "1층석"));

        assertThatThrownBy(() -> service.ensure(template("T@1", 80, "1층석")))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("버전");
        assertThatThrownBy(() -> service.ensure(template("T@1", 70, "VIP"))).isInstanceOf(IllegalStateException.class);
        service.ensure(template("T@2", 80, "1층석"));

        assertThat(repository.findSeatRows("T@1")).hasSize(70);
        assertThat(repository.findSeatRows("T@2")).hasSize(80);
    }

    static Template template(String key, int seats, String grade) {
        return new Template(key, seats, List.of(), List.of(new Grade(grade, 1000)));
    }
}
