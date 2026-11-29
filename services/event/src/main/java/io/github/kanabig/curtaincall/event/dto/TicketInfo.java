package io.github.kanabig.curtaincall.event.dto;

import java.util.List;

/** 예매 메일에 넣는 표기 정보. seats에는 회차 공연장에 있는 좌석만 담긴다. */
public record TicketInfo(String performanceName, String startAt, List<Seat> seats) {

    public record Seat(long seatId, int floor, String section, String row, int number) {}
}
