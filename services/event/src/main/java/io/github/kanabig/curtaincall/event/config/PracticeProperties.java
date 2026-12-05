package io.github.kanabig.curtaincall.event.config;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/** 연습 회차(PRA-1) 설정. 좌석 수 상한과 보존 시간, 만료 정리 주기. */
@ConfigurationProperties("curtaincall.practice")
public record PracticeProperties(
        @DefaultValue("500") int maxSeats,
        @DefaultValue("1h") Duration retention,
        @DefaultValue("30s") Duration purgeInterval,
        @DefaultValue("100") int purgeBatch,
        @DefaultValue("7d") Duration startAfterOpen) {}
