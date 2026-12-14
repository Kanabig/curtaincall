package io.github.kanabig.curtaincall.event.service;

import io.github.kanabig.curtaincall.common.web.error.BusinessException;
import io.github.kanabig.curtaincall.event.dto.LayoutView;
import io.github.kanabig.curtaincall.event.error.EventErrorCode;
import io.github.kanabig.curtaincall.event.repository.HallSeatRepository;
import io.github.kanabig.curtaincall.event.repository.HallSeatRepository.SectionCount;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import org.springframework.stereotype.Service;

/** 저장한 좌석 템플릿을 읽는다. 설정에서 빠진 옛 버전도 그 템플릿으로 만든 회차가 있으므로 설정이 아니라 DB가 기준이다. */
@Service
public class LayoutQueryService {

    private final HallSeatRepository seats;

    public LayoutQueryService(HallSeatRepository seats) {
        this.seats = seats;
    }

    /** 공연장 배치(등급 없음)는 템플릿이 아니라 LAYOUT_NOT_FOUND다. */
    public LayoutView get(String key) {
        List<SectionCount> counts = seats.countTemplateSections(key);
        // DB 비교는 대소문자를 가리지 않으므로 저장한 키와 글자까지 같은지 본다
        if (counts.isEmpty() || !counts.getFirst().layoutKey().equals(key)) {
            throw new BusinessException(EventErrorCode.LAYOUT_NOT_FOUND);
        }
        Map<String, Integer> byGrade = new LinkedHashMap<>();
        Map<Integer, Set<String>> byFloor = new TreeMap<>();
        for (SectionCount c : counts) {
            byGrade.merge(c.grade(), c.seats(), Integer::sum);
            byFloor.computeIfAbsent(c.floor(), f -> new LinkedHashSet<>()).add(c.section());
        }
        int total = byGrade.values().stream().mapToInt(Integer::intValue).sum();
        int cumulative = 0;
        var grades = new ArrayList<LayoutView.Grade>();
        for (var grade : byGrade.entrySet()) {
            cumulative += grade.getValue();
            grades.add(new LayoutView.Grade(grade.getKey(), (int) (cumulative * 1000L / total)));
        }
        List<LayoutView.Floor> floors = byFloor.entrySet().stream()
                .map(e -> new LayoutView.Floor(e.getKey(), List.copyOf(e.getValue())))
                .toList();
        return new LayoutView(key, total, grades, floors);
    }
}
