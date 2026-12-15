package io.github.kanabig.curtaincall.round.domain;

/** 라운드 크기. 크기마다 미종료 라운드가 하나씩 돌고, 설정은 {@code round.scales.<size>}에 있다. */
public enum Scale {
    SMALL,
    MEDIUM,
    LARGE
}
