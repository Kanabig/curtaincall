package io.github.kanabig.curtaincall.round.service;

/** 라운드가 끝났다(ENDED로 전이했다). 정리처럼 tick 밖에서 돌릴 후속 작업을 깨운다. */
public record RoundEnded(long roundId) {}
