package io.github.kanabig.curtaincall.event.entity;

import java.time.Instant;
import java.util.List;

/**
 * 판매 회차. 이벤트에 싣는 값은 모두 여기 있다. 좌석 템플릿으로 만든 회차는 layoutKey만, 공연 회차는 performanceId·venueId만 있다.
 */
public record SaleSession(
        long id,
        Long performanceId,
        String venueId,
        String layoutKey,
        Instant startAt,
        Instant saleOpenAt,
        List<Price> prices,
        int admissionPerSecond,
        int maxActiveUsers,
        Lifecycle lifecycle,
        int closingVersion) {

    /** 저장 상태. 뒤로 가는 전이는 없다. CLOSING부터는 새 판매가 없고, CLOSED는 reservation이 진행 중인 일이 없다고 확인한 상태다. */
    public enum Lifecycle {
        ON_SALE,
        CLOSING,
        CLOSED,
        DELETED
    }

    /** 좌석을 읽을 배치. 공연 회차는 공연장 배치(키가 공연장 ID)를 쓴다. */
    public String seatLayoutKey() {
        return layoutKey != null ? layoutKey : venueId;
    }

    public boolean closed() {
        return lifecycle != Lifecycle.ON_SALE;
    }

    public record Price(String grade, int price) {}
}
