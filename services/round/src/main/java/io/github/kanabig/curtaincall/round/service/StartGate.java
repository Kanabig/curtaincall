package io.github.kanabig.curtaincall.round.service;

/** 대기실을 열기 전 확인. 봇 계정 선준비가 덜 끝났으면 열지 않는다. */
@FunctionalInterface
public interface StartGate {

    /** 목표 봇 수가 {@code bots}인 라운드의 대기실을 열어도 되는지. */
    boolean allows(int bots);
}
