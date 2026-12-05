package io.github.kanabig.curtaincall.round.domain;

/** 라운드 단계. 대기실, 오픈, 매진, 취소표 구간, 결과 순으로 흐르고 ENDED가 끝이다. */
public enum Phase {
    WAITING,
    OPEN,
    SOLD_OUT,
    RELEASE,
    RESULT,
    ENDED
}
