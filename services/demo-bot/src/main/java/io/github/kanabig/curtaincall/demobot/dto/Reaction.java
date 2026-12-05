package io.github.kanabig.curtaincall.demobot.dto;

/** 봇이 호출 사이에 두는 간격. 실제 간격은 이 값의 ±30% 지터. */
public enum Reaction {
    SLOW(1500),
    NORMAL(600),
    FAST(150);

    private final long intervalMillis;

    Reaction(long intervalMillis) {
        this.intervalMillis = intervalMillis;
    }

    public long intervalMillis() {
        return intervalMillis;
    }
}
