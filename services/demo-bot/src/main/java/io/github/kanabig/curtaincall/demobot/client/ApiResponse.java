package io.github.kanabig.curtaincall.demobot.client;

import tools.jackson.databind.JsonNode;

/**
 * gateway 응답. 연결 실패·시간 초과는 상태 0, 코드 {@code IO_ERROR}로 돌려준다. {@code throttled}는 이 호출을 위해 429를 받고 기다린 횟수다.
 */
public record ApiResponse(int status, String code, JsonNode body, int throttled) {

    public boolean ok() {
        return status >= 200 && status < 300;
    }

    public boolean is(String errorCode) {
        return errorCode.equals(code);
    }

    public boolean ioError() {
        return status == 0;
    }

    public String text(String field) {
        JsonNode node = body == null ? null : body.get(field);
        return node == null || node.isNull() ? null : node.asString();
    }
}
