package io.github.kanabig.curtaincall.demobot.error;

import io.github.kanabig.curtaincall.common.web.error.ErrorCode;
import org.springframework.http.HttpStatus;

public enum PracticeErrorCode implements ErrorCode {
    PRACTICE_NOT_FOUND(HttpStatus.NOT_FOUND, "연습을 찾을 수 없다"),
    PRACTICE_BUSY(HttpStatus.CONFLICT, "다른 연습이 진행 중이다. 끝난 뒤 다시 시작한다"),
    PRACTICE_UNAVAILABLE(HttpStatus.SERVICE_UNAVAILABLE, "연습을 준비하지 못했다");

    private final HttpStatus status;
    private final String message;

    PracticeErrorCode(HttpStatus status, String message) {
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
