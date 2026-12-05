package io.github.kanabig.curtaincall.queue.repository;

/** 회차별 Redis 키. */
final class QueueKeys {

    static final String OPEN = "q:open";

    private QueueKeys() {}

    static String seq(long sid) {
        return "q:" + sid + ":seq";
    }

    static String waiting(long sid) {
        return "q:" + sid + ":waiting";
    }

    static String seen(long sid) {
        return "q:" + sid + ":seen";
    }

    static String active(long sid) {
        return "q:" + sid + ":active";
    }

    /** 활성 사용자의 마지막 활동 시각(ms). gateway가 예매 API 요청 때 갱신한다. 키 이름은 gateway의 EntryActivity와 맞춘다. */
    static String activity(long sid) {
        return "q:" + sid + ":activity";
    }

    /** 같은 초에 입장 처리를 한 번만 하도록 잡는 키의 접두. 스크립트가 뒤에 epochSecond를 붙인다. */
    static String tickPrefix(long sid) {
        return "q:" + sid + ":tick:";
    }

    /** 사용자별 진입 시각·첫 순번·입장 시각 기록. 필드는 {@code <userId>:in|rank|adm}. 결과 조회용이라 하루 뒤 만료된다. */
    static String log(long sid) {
        return "q:" + sid + ":log";
    }

    static String conf(long sid) {
        return "q:" + sid + ":conf";
    }
}
