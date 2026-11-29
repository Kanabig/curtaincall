package io.github.kanabig.curtaincall.notification.service;

import io.github.kanabig.curtaincall.notification.client.TicketInfo;
import java.text.NumberFormat;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.stream.Collectors;
import tools.jackson.databind.JsonNode;

/** [NTF-1] 메일 본문. 좌석 ID는 내부 값이라 넣지 않는다. */
final class MailBody {

    private static final ZoneOffset KST = ZoneOffset.ofHours(9);
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("yyyy년 M월 d일(E)", Locale.KOREA);
    private static final DateTimeFormatter DATE_TIME =
            DateTimeFormatter.ofPattern("yyyy년 M월 d일(E) HH:mm", Locale.KOREA);

    private MailBody() {}

    /** info가 null이면 공연 정보 없이 만든다. */
    static String of(String lead, JsonNode payload, TicketInfo info, int seatCount, boolean cancellable) {
        List<String> lines = new ArrayList<>();
        lines.add(lead);
        lines.add("");
        if (payload.hasNonNull("reservationId")) {
            lines.add("예매 번호: " + payload.get("reservationId").asText());
        }
        lines.add("주문 번호: " + payload.path("orderId").asText());
        OffsetDateTime startAt = null;
        if (info != null) {
            startAt = OffsetDateTime.parse(info.startAt()).withOffsetSameInstant(KST);
            lines.add("공연: " + info.performanceName());
            lines.add("일시: " + DATE_TIME.format(startAt));
            // 일부만 찾았으면 예매 좌석이 그것뿐인 것처럼 보이므로 줄 자체를 뺀다
            if (seatCount > 0 && info.seats().size() == seatCount) {
                lines.add("좌석: " + info.seats().stream().map(MailBody::label).collect(Collectors.joining(", ")));
            }
        }
        lines.add("금액: "
                + NumberFormat.getIntegerInstance(Locale.KOREA)
                        .format(payload.path("amount").asLong()) + "원");
        if (cancellable && startAt != null) {
            lines.add("취소 기한: " + DATE.format(startAt.minusDays(1)) + " 23:59까지");
        }
        return String.join("\n", lines);
    }

    private static String label(TicketInfo.Seat seat) {
        return seat.floor() + "층 " + seat.section() + "구역 " + seat.row() + "열 " + seat.number() + "번";
    }
}
