package io.github.kanabig.curtaincall.event.error;

import io.github.kanabig.curtaincall.common.web.error.ErrorCode;
import org.springframework.http.HttpStatus;

public enum EventErrorCode implements ErrorCode {
    FORBIDDEN(HttpStatus.FORBIDDEN, "관리자만 사용할 수 있음"),
    PERFORMANCE_NOT_FOUND(HttpStatus.NOT_FOUND, "공연을 찾을 수 없음"),
    PERFORMANCE_NOT_SYNCED(HttpStatus.CONFLICT, "상세 동기화가 끝나지 않은 공연"),
    HALL_UNKNOWN(HttpStatus.CONFLICT, "공연장 정보를 알 수 없는 공연"),
    HALL_NO_SEAT_SCALE(HttpStatus.CONFLICT, "공연장 객석 수가 없거나 0인 공연"),
    HALL_SEAT_SCALE_TOO_LARGE(HttpStatus.CONFLICT, "공연장 객석 수가 상한을 넘는 공연"),
    LAYOUT_NOT_FOUND(HttpStatus.NOT_FOUND, "좌석 템플릿을 찾을 수 없음"),
    SESSION_NOT_FOUND(HttpStatus.NOT_FOUND, "회차를 찾을 수 없음"),
    SESSION_NOT_ON_SALE(HttpStatus.CONFLICT, "닫은 회차는 수정할 수 없음"),
    SESSION_NOT_CLOSED(HttpStatus.CONFLICT, "닫기가 끝난 회차만 삭제할 수 있음"),
    IDEMPOTENCY_KEY_REUSED(HttpStatus.CONFLICT, "같은 Idempotency-Key로 다른 요청을 보냄"),
    PRICE_GRADE_MISMATCH(HttpStatus.BAD_REQUEST, "가격 등급이 좌석 배치의 등급과 맞지 않음"),
    SESSION_EDIT_LOCKED(HttpStatus.CONFLICT, "판매 오픈 10분 전부터는 입장 속도와 활성 상한만 수정할 수 있음"),
    KOPIS_QUOTA_LOW(HttpStatus.CONFLICT, "KOPIS 남은 호출 수가 부족함"),
    KOPIS_SYNC_IN_PROGRESS(HttpStatus.CONFLICT, "KOPIS 동기화가 이미 실행 중(정기 또는 수동)");

    private final HttpStatus status;
    private final String message;

    EventErrorCode(HttpStatus status, String message) {
        this.status = status;
        this.message = message;
    }

    @Override
    public String code() {
        return name();
    }

    @Override
    public HttpStatus status() {
        return status;
    }

    @Override
    public String message() {
        return message;
    }
}
