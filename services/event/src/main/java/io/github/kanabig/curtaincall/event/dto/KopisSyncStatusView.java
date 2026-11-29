package io.github.kanabig.curtaincall.event.dto;

import io.github.kanabig.curtaincall.event.entity.SyncStatus;

/**
 * [ADM-4] 수동 동기화 상태. metered가 false면(fixture) 호출 수를 세지 않는다. lastRun은 정기·수동을 통틀어 가장 최근 실행이고 없으면 null이다.
 */
public record KopisSyncStatusView(boolean metered, int dailyLimit, int remaining, int syncMaxCalls, LastRun lastRun) {

    /** calls·listed·detailsFetched는 실행이 끝날 때 기록된다. */
    public record LastRun(long id, SyncStatus status, int calls, int listed, int detailsFetched, String error) {}
}
