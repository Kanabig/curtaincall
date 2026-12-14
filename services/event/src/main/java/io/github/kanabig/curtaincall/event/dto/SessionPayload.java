package io.github.kanabig.curtaincall.event.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.github.kanabig.curtaincall.event.entity.SaleSession;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;

/**
 * SessionCreated·SessionUpdated·SessionClosing·SessionClosed payload. 부분 변경이 아니라 바뀐 뒤 전체 값이고 좌석 목록은 없다. compaction으로 마지막 레코드만 남아도 닫힌 것을 알 수 있게 판매 상태를 항상 싣는다. 닫은 회차의 상태는 SUSPENDED이고 closingVersion은 닫은 회차에만 싣는다. 시각은 오프셋을 포함한 ISO-8601 문자열이다(소비자가
 * {@code OffsetDateTime.parse}로 읽는다). layoutKey·scale은 템플릿 회차에만, performanceId·venueId는 공연 회차에만 있다. rules는 회차 단위 규칙 자리이고, 키가 없으면 서비스 전역 설정을 쓴다.
 */
public record SessionPayload(
        long sessionId,
        @JsonInclude(JsonInclude.Include.NON_NULL) Long performanceId,
        @JsonInclude(JsonInclude.Include.NON_NULL) String venueId,
        String startAt,
        String saleOpenAt,
        List<PriceItem> prices,
        int admissionPerSecond,
        int maxActiveUsers,
        SaleState status,
        @JsonInclude(JsonInclude.Include.NON_NULL) String layoutKey,
        @JsonInclude(JsonInclude.Include.NON_NULL) String scale,
        Map<String, Object> rules,
        @JsonInclude(JsonInclude.Include.NON_NULL) Integer closingVersion) {

    public record PriceItem(String grade, int price) {}

    public static SessionPayload of(SaleSession s, ZoneId zone, Instant now) {
        return new SessionPayload(
                s.id(),
                s.performanceId(),
                s.venueId(),
                format(s.startAt(), zone),
                format(s.saleOpenAt(), zone),
                s.prices().stream()
                        .map(p -> new PriceItem(p.grade(), p.price()))
                        .toList(),
                s.admissionPerSecond(),
                s.maxActiveUsers(),
                SaleState.of(s.closed(), s.saleOpenAt(), s.startAt(), now),
                s.layoutKey(),
                scale(s.layoutKey()),
                Map.of(),
                s.closingVersion() == 0 ? null : s.closingVersion());
    }

    /** 템플릿 키(이름@버전)의 이름이 규모다. */
    private static String scale(String layoutKey) {
        return layoutKey == null ? null : layoutKey.substring(0, layoutKey.indexOf('@'));
    }

    private static String format(Instant instant, ZoneId zone) {
        return DateTimeFormatter.ISO_OFFSET_DATE_TIME.format(OffsetDateTime.ofInstant(instant, zone));
    }
}
