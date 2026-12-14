package io.github.kanabig.curtaincall.event.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.time.LocalDate;
import java.util.List;
import tools.jackson.databind.JsonNode;

/** 조회 API 응답. */
public final class PerformanceQueryDtos {

    private PerformanceQueryDtos() {}

    public record PriceItem(String grade, int price) {}

    public record SessionItem(
            long id,
            String startAt,
            String saleOpenAt,
            SaleState saleState,
            List<PriceItem> prices,
            int admissionPerSecond,
            int maxActiveUsers) {}

    public record PerformanceDetail(
            long id,
            String kopisId,
            String name,
            String genre,
            String area,
            PerformanceState state,
            LocalDate startDate,
            LocalDate endDate,
            boolean openRun,
            String venueId,
            String facilityName,
            String poster,
            String runtime,
            String age,
            String priceGuidance,
            String dateGuidance,
            JsonNode relates,
            List<String> grades,
            List<SessionItem> sessions,
            String cast,
            String producer,
            List<String> introImages,
            List<Category> categories,
            VenueInfo venue) {}

    /** 공연장 시설. 값이 확인되지 않으면 null이다. */
    public record VenueInfo(
            String phone,
            String website,
            Boolean parkingLot,
            KopisFacility.Accessibility accessibility,
            KopisFacility.Amenities amenities) {}

    public record SessionDetail(
            long id,
            @JsonInclude(JsonInclude.Include.NON_NULL) Long performanceId,
            String startAt,
            String saleOpenAt,
            SaleState saleState,
            List<PriceItem> prices,
            int admissionPerSecond,
            int maxActiveUsers) {}
}
