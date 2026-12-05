package io.github.kanabig.curtaincall.round.service;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.OptionalLong;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** access token(JWT) 본문의 {@code sub}에서 사용자 ID를 읽는다. 서명은 검증하지 않는다. 로그인 응답으로 받은 우리 봇 토큰의 식별에만 쓴다. */
final class TokenSubject {

    private static final Pattern SUB = Pattern.compile("\"sub\"\\s*:\\s*\"?(\\d+)\"?");

    private TokenSubject() {}

    static OptionalLong of(String token) {
        if (token == null) {
            return OptionalLong.empty();
        }
        String[] parts = token.split("\\.");
        if (parts.length < 2) {
            return OptionalLong.empty();
        }
        try {
            String payload = new String(Base64.getUrlDecoder().decode(parts[1]), StandardCharsets.UTF_8);
            Matcher m = SUB.matcher(payload);
            return m.find() ? OptionalLong.of(Long.parseLong(m.group(1))) : OptionalLong.empty();
        } catch (IllegalArgumentException e) {
            return OptionalLong.empty();
        }
    }
}
