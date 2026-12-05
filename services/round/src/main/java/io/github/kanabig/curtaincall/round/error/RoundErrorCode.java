package io.github.kanabig.curtaincall.round.error;

import io.github.kanabig.curtaincall.common.web.error.ErrorCode;
import org.springframework.http.HttpStatus;

public enum RoundErrorCode implements ErrorCode {
    ROUND_UNAVAILABLE(HttpStatus.SERVICE_UNAVAILABLE, "라운드를 준비하지 못했다"),
    NOT_JOINED(HttpStatus.CONFLICT, "대기실에 참가하지 않았다. 먼저 참가한다"),
    ROUND_RESULT_NOT_FOUND(HttpStatus.NOT_FOUND, "라운드 결과가 없다");

    private final HttpStatus status;
    private final String message;

    RoundErrorCode(HttpStatus status, String message) {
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
