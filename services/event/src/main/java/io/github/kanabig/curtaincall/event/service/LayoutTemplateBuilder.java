package io.github.kanabig.curtaincall.event.service;

import io.github.kanabig.curtaincall.event.config.LayoutProperties.Grade;
import io.github.kanabig.curtaincall.event.config.LayoutProperties.Section;
import io.github.kanabig.curtaincall.event.config.LayoutProperties.Template;
import io.github.kanabig.curtaincall.event.dto.SeatSpec;
import io.github.kanabig.curtaincall.event.repository.HallSeatRepository.SeatRow;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

/**
 * 템플릿 정의를 좌석 목록으로 만든다. 같은 정의면 좌석 ID까지 같은 결과가 나온다. 좌석 ID는 y 다음 x 순서로 1부터 매긴다.
 *
 * <p>등급 경계는 열 사이에만 둔다. 경계 비율에 가장 가까운 열 경계를 쓰고, 열의 가운데가 경계에 정확히 걸리면 그 열은 앞 등급이다.
 */
@Component
public class LayoutTemplateBuilder {

    private static final Pattern KEY = Pattern.compile("[A-Z0-9_]+@[1-9][0-9]*");
    private static final int MAX_KEY_LENGTH = 30;
    private static final int MAX_GRADE_LENGTH = 10;

    private final SeatLayoutGenerator generator;

    public LayoutTemplateBuilder(SeatLayoutGenerator generator) {
        this.generator = generator;
    }

    public List<SeatRow> build(Template template) {
        validate(template);
        List<SeatSpec> specs = new ArrayList<>(
                template.seats() != null
                        ? generator.generate(template.seats(), null)
                        : rectangles(template.sections()));
        specs.sort(Comparator.comparingInt(SeatSpec::y).thenComparingInt(SeatSpec::x));
        rejectOverlaps(template, specs);
        return assign(template, specs);
    }

    /** 열 이름·번호는 층 안에서, 좌표는 배치 전체에서 겹치면 안 된다(hall_seat의 UNIQUE 제약). 저장하다 실패하기 전에 거절한다. */
    private static void rejectOverlaps(Template template, List<SeatSpec> specs) {
        Set<String> positions = new HashSet<>();
        Set<String> points = new HashSet<>();
        for (SeatSpec s : specs) {
            if (!positions.add(s.floor() + "/" + s.row() + "/" + s.number())) {
                throw invalid(template, "좌석이 겹친다: " + s.floor() + "층 " + s.row() + "열 " + s.number() + "번");
            }
            if (!points.add(s.x() + "," + s.y())) {
                throw invalid(template, "좌표가 겹친다: x=" + s.x() + " y=" + s.y());
            }
        }
    }

    private static List<SeatSpec> rectangles(List<Section> sections) {
        List<SeatSpec> seats = new ArrayList<>();
        for (Section s : sections) {
            for (int r = 0; r < s.rows(); r++) {
                String row = s.rowPrefix() == null ? SeatLayoutGenerator.rowLabel(r) : s.rowPrefix() + (r + 1);
                for (int n = 1; n <= s.seatsPerRow(); n++) {
                    seats.add(new SeatSpec(s.floor(), s.name(), row, n, s.x() + n - 1, s.y() + r, 0, false));
                }
            }
        }
        return seats;
    }

    /** y가 같은 좌석을 한 열로 보고 열 단위로 depth와 등급을 정한다. */
    private static List<SeatRow> assign(Template template, List<SeatSpec> specs) {
        int total = specs.size();
        List<Grade> grades = template.grades();
        List<SeatRow> result = new ArrayList<>(total);
        Set<String> used = new HashSet<>();
        int start = 0;
        while (start < total) {
            int end = start + 1;
            while (end < total && specs.get(end).y() == specs.get(start).y()) {
                end++;
            }
            int depth = (int) (start * 1000L / total);
            // 열 가운데의 천분율 (start + end) / 2 / total * 1000 <= upToDepth 를 정수로 비교한다
            long middle = (long) (start + end) * 500;
            int grade = 0;
            while (grade < grades.size() - 1
                    && middle > (long) grades.get(grade).upToDepth() * total) {
                grade++;
            }
            String name = grades.get(grade).name();
            used.add(name);
            for (int i = start; i < end; i++) {
                SeatSpec s = specs.get(i);
                result.add(new SeatRow(
                        i + 1L,
                        new SeatSpec(s.floor(), s.section(), s.row(), s.number(), s.x(), s.y(), depth, s.wheelchair()),
                        name));
            }
            start = end;
        }
        if (used.size() != grades.size()) {
            throw invalid(template, "좌석이 없는 등급이 있다");
        }
        return result;
    }

    private static void validate(Template template) {
        String key = template.key();
        if (key == null || key.length() > MAX_KEY_LENGTH || !KEY.matcher(key).matches()) {
            throw invalid(template, "키는 이름@버전이어야 한다");
        }
        if ((template.seats() == null) == template.sections().isEmpty()) {
            throw invalid(template, "seats와 sections 중 하나만 정해야 한다");
        }
        if (template.sections().stream().anyMatch(s -> s.rows() < 1 || s.seatsPerRow() < 1 || s.name() == null)) {
            throw invalid(template, "구역에는 이름과 1 이상의 열 수·열당 좌석 수가 필요하다");
        }
        if (template.grades() == null || template.grades().isEmpty()) {
            throw invalid(template, "등급이 없다");
        }
        Set<String> names = new HashSet<>();
        int previous = 0;
        for (Grade grade : template.grades()) {
            String name = grade.name();
            if (name == null || name.isBlank() || name.length() > MAX_GRADE_LENGTH || !names.add(name)) {
                throw invalid(template, "등급명은 겹치지 않는 1~10자여야 한다: " + name);
            }
            if (grade.upToDepth() <= previous) {
                throw invalid(template, "등급 경계는 커져야 한다");
            }
            previous = grade.upToDepth();
        }
        if (previous != 1000) {
            throw invalid(template, "마지막 등급 경계는 1000이어야 한다");
        }
    }

    private static IllegalStateException invalid(Template template, String reason) {
        return new IllegalStateException("좌석 템플릿 정의가 잘못되었다 key=" + template.key() + ": " + reason);
    }
}
