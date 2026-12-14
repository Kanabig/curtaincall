package io.github.kanabig.curtaincall.event.config;

import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * 좌석 템플릿 정의. 한 번 쓴 버전은 바꾸지 않고, 바꿀 때는 키의 버전을 올린다(좌석 ID와 등급을 회차 재고·결과 기록이 참조한다).
 *
 * @param templates 기동 때 없으면 만드는 템플릿
 */
@ConfigurationProperties("curtaincall.layout")
public record LayoutProperties(@DefaultValue List<Template> templates) {

    /**
     * @param key 이름@버전(예: SMALL@1)
     * @param seats 객석 수만 정하고 배치는 생성기에 맡길 때
     * @param sections 구역을 직접 정할 때. seats와 함께 쓰지 않는다
     * @param grades 무대 앞에서 뒤로 가는 순서의 등급
     */
    public record Template(
            String key, Integer seats, @DefaultValue List<Section> sections, List<Grade> grades) {}

    /**
     * 직사각형 구역. x, y는 왼쪽 앞 좌석의 격자 좌표다.
     *
     * @param rowPrefix 있으면 열 이름이 접두어+번호(R1, R2 …), 없으면 A, B …
     */
    public record Section(
            int floor,
            String name,
            int rows,
            int seatsPerRow,
            String rowPrefix,
            @DefaultValue("1") int x,
            @DefaultValue("1") int y) {}

    /** @param upToDepth 이 등급까지의 누적 좌석 비율(천분율). 마지막 등급은 1000 */
    public record Grade(String name, int upToDepth) {}
}
