package io.github.kanabig.curtaincall.reservation.entity;

import java.time.Instant;
import java.util.List;

/**
 * 본인이 가진 점유.
 *
 * @param orderId 이 점유로 만든 주문. 없으면 null
 * @param paying 결제가 진행 중인지. 진행 중이면 만료 시각이 지났어도 점유가 남아 있다
 */
public record OwnHold(String holdId, List<Long> seatIds, Instant expiresAt, String orderId, boolean paying) {}
