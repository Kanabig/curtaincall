package io.github.kanabig.curtaincall.event.dto;

import java.util.List;

/**
 * 좌석 템플릿 요약. 좌석 목록은 회차 배치도에서 읽는다.
 *
 * @param grades 무대 앞에서 뒤로 가는 순서
 */
public record LayoutView(String key, int seatCount, List<Grade> grades, List<Floor> floors) {

    /** @param upToDepth 이 등급까지의 누적 좌석 비율(천분율). 마지막 등급은 1000 */
    public record Grade(String name, int upToDepth) {}

    public record Floor(int floor, List<String> sections) {}
}
