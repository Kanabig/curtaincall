package io.github.kanabig.curtaincall.reservation.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/** cardToken 상한은 payment.card_token 열 길이와 같다. 더 길면 payment가 명령을 저장하지 못해 주문이 끝나지 않는다. */
public record StartPaymentRequest(
        @Pattern(regexp = "CARD") String method,
        @NotBlank @Size(max = 64) String cardToken) {}
