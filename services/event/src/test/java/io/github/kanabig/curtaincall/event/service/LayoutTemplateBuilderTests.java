package io.github.kanabig.curtaincall.event.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.kanabig.curtaincall.event.config.LayoutProperties.Grade;
import io.github.kanabig.curtaincall.event.config.LayoutProperties.Section;
import io.github.kanabig.curtaincall.event.config.LayoutProperties.Template;
import io.github.kanabig.curtaincall.event.repository.HallSeatRepository.SeatRow;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.LongStream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class LayoutTemplateBuilderTests {

    final LayoutTemplateBuilder builder = new LayoutTemplateBuilder(new SeatLayoutGenerator());

    static Template rectangle(int rows, int seatsPerRow, Grade... grades) {
        return new Template("T@1", null, List.of(new Section(1, "A", rows, seatsPerRow, "R", 1, 1)), List.of(grades));
    }

    @Test
    @DisplayName("객석 수만 정한 70석은 생성기와 같은 배치(6열 12·12·12·12·12·10)이고 좌석 ID가 1~70이다")
    void generatedSeventySeats() {
        List<SeatRow> seats = builder.build(new Template("SMALL@1", 70, List.of(), List.of(new Grade("1층석", 1000))));

        assertThat(seats).extracting(SeatRow::spec).isEqualTo(new SeatLayoutGenerator().generate(70, null));
        assertThat(seats)
                .extracting(SeatRow::seatId)
                .containsExactlyElementsOf(LongStream.rangeClosed(1, 70).boxed().toList());
        assertThat(seats.stream().collect(Collectors.groupingBy(s -> s.spec().row(), Collectors.counting())))
                .containsOnly(
                        java.util.Map.entry("A", 12L),
                        java.util.Map.entry("B", 12L),
                        java.util.Map.entry("C", 12L),
                        java.util.Map.entry("D", 12L),
                        java.util.Map.entry("E", 12L),
                        java.util.Map.entry("F", 10L));
    }

    @Test
    @DisplayName("100열 × 100석 구역의 좌석 ID는 (열-1)×100+번호다")
    void rectangleSeatIds() {
        List<SeatRow> seats = builder.build(rectangle(100, 100, new Grade("전석", 1000)));

        assertThat(seats).hasSize(10_000).allSatisfy(s -> {
            int row = Integer.parseInt(s.spec().row().substring(1));
            assertThat(s.seatId()).isEqualTo((row - 1) * 100L + s.spec().number());
        });
        assertThat(seats.getLast().spec().row()).isEqualTo("R100");
        assertThat(seats.getLast().spec().depth()).isEqualTo(990);
    }

    @ParameterizedTest(name = "경계 {0}‰ → 앞 {1}열")
    @CsvSource({"124,0", "125,1", "374,1", "375,2", "500,2", "624,2", "625,3"})
    @DisplayName("등급 경계는 가장 가까운 열 경계이고, 열 가운데에 걸리면 앞 등급이다")
    void gradeBoundarySnapsToRow(int upTo, int frontRows) {
        Template template = rectangle(4, 10, new Grade("VIP", upTo), new Grade("A", 1000));

        if (frontRows == 0) {
            assertThatThrownBy(() -> builder.build(template)).hasMessageContaining("좌석이 없는 등급");
            return;
        }
        List<SeatRow> seats = builder.build(template);

        assertThat(seats.stream().filter(s -> s.grade().equals("VIP"))).hasSize(frontRows * 10);
        assertThat(seats.getFirst().grade()).isEqualTo("VIP");
        assertThat(seats.getLast().grade()).isEqualTo("A");
    }

    @Test
    @DisplayName("정의가 잘못되면 만들지 않는다")
    void invalidDefinitions() {
        Grade all = new Grade("전석", 1000);
        assertThatThrownBy(() -> builder.build(new Template("SMALL", 70, List.of(), List.of(all))))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> builder.build(new Template("T@1", null, List.of(), List.of(all))))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> builder.build(rectangle(4, 10))).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> builder.build(rectangle(4, 10, new Grade("A", 900))))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> builder.build(rectangle(4, 10, new Grade("A", 500), new Grade("A", 1000))))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    @DisplayName("구역끼리 열 이름·번호나 좌표가 겹치면 만들지 않는다")
    void overlappingSections() {
        Section front = new Section(1, "A", 2, 2, "R", 1, 1);

        assertThatThrownBy(() -> builder.build(sections(front, new Section(1, "B", 2, 2, "R", 4, 1))))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("좌석이 겹친다");
        assertThatThrownBy(() -> builder.build(sections(front, new Section(1, "B", 2, 2, "S", 2, 1))))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("좌표가 겹친다");
    }

    static Template sections(Section... sections) {
        return new Template("T@1", null, List.of(sections), List.of(new Grade("전석", 1000)));
    }
}
