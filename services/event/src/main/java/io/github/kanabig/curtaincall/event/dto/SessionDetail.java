package io.github.kanabig.curtaincall.event.dto;

import java.util.List;

public record SessionDetail(
        long id,
        String startAt,
        String saleOpenAt,
        SaleState saleState,
        List<SessionPayload.PriceItem> prices,
        int admissionPerSecond,
        int maxActiveUsers) {}
