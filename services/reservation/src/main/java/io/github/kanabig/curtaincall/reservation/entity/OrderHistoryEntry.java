package io.github.kanabig.curtaincall.reservation.entity;

import java.time.Instant;

/** 주문 상태 전이 한 건. */
public record OrderHistoryEntry(String orderId, long userId, String status, Instant occurredAt) {}
