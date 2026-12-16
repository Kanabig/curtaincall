package io.github.kanabig.curtaincall.reservation.config;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * 주문·결제 설정. {@code minHoldRemaining}은 결제 시작에 필요한 점유 남은 시간, {@code responseTimeout}은 결제 응답을 기다리다 명령을 다시 보내는 시간,
 * {@code maxResends}는 넘기면 알리는 재전송 횟수, {@code paymentTimeout}은 결제 시작부터 승인 응답을 포기하기까지의 시간, {@code paymentHoldExtension}은 결제 시작(재전송 포함) 때 점유 만료를 최소 이 시간 뒤로 늘려 두는 시간이다(0이면 늘리지 않는다). 한도는 결제 진행 표시로 지킨다.
 */
@ConfigurationProperties("curtaincall.order")
public record OrderProperties(
        @DefaultValue("30s") Duration minHoldRemaining,
        @DefaultValue("2m") Duration responseTimeout,
        @DefaultValue("3") int maxResends,
        @DefaultValue("15m") Duration paymentHoldExtension,
        @DefaultValue("15m") Duration paymentTimeout) {}
