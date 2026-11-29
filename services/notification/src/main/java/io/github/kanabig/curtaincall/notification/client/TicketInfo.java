package io.github.kanabig.curtaincall.notification.client;

import java.util.List;

public record TicketInfo(String performanceName, String startAt, List<Seat> seats) {

    public record Seat(int floor, String section, String row, int number) {}
}
