package io.github.kanabig.curtaincall.demobot.error;

import io.github.kanabig.curtaincall.common.web.error.ErrorCode;
import org.springframework.http.HttpStatus;

/** 연습 회차 생성이 실패했을 때 event가 준 상태와 코드를 그대로 돌려주기 위한 코드. */
public record UpstreamErrorCode(String code, HttpStatus status, String message) implements ErrorCode {}
