package io.github.kanabig.curtaincall.queue.dto;

/**
 * 사용자 한 명의 대기열 기록. 시각은 Redis 서버 기준 epoch ms다. {@code initialPosition}은 처음 들어왔을 때의 순번(1부터)이고, 입장 전이면 {@code admittedAtMs}가
 * null이다.
 */
public record EntryRecord(long userId, Long enteredAtMs, Long initialPosition, Long admittedAtMs) {}
