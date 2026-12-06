package io.github.kanabig.curtaincall.round.service;

import io.github.kanabig.curtaincall.round.config.RoundProperties;
import io.github.kanabig.curtaincall.round.config.ScaleProperties;
import io.github.kanabig.curtaincall.round.domain.Round;
import io.github.kanabig.curtaincall.round.domain.Scale;
import io.github.kanabig.curtaincall.round.dto.LobbyResponse;
import io.github.kanabig.curtaincall.round.dto.RoundListResponse;
import io.github.kanabig.curtaincall.round.dto.RulesResponse;
import io.github.kanabig.curtaincall.round.service.LobbyService.Status;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import org.springframework.stereotype.Service;

/** 대기실·라운드 목록 응답을 만든다. 상태는 LobbyService, 봇 수는 엔진, 규칙은 라운드 설정에서 읽는다. */
@Service
public class RoundView {

    private final LobbyService lobby;
    private final RoundEngine engine;
    private final RoundProperties properties;
    private final ScaleProperties scales;
    private final Clock clock;

    public RoundView(
            LobbyService lobby, RoundEngine engine, RoundProperties properties, ScaleProperties scales, Clock clock) {
        this.lobby = lobby;
        this.engine = engine;
        this.properties = properties;
        this.scales = scales;
        this.clock = clock;
    }

    public LobbyResponse lobby(Scale scale, Status status) {
        Round round = status.round();
        return LobbyResponse.of(
                scale,
                round,
                status.participants(),
                bots(round, status.participants()),
                Instant.now(clock),
                RulesResponse.of(scales.rules(scale)));
    }

    public RoundListResponse list() {
        Instant now = Instant.now(clock);
        List<RoundListResponse.Item> items = Arrays.stream(Scale.values())
                .map(scale -> item(scale, lobby.status(), now))
                .toList();
        return new RoundListResponse(now, items);
    }

    private RoundListResponse.Item item(Scale scale, Status status, Instant now) {
        Round round = status.round();
        String phase = "IDLE";
        Long opensIn = null;
        if (round != null) {
            switch (round.phase()) {
                case WAITING -> {
                    phase = "WAITING";
                    opensIn = Math.max(
                            0, Duration.between(now, round.saleOpenAt()).toSeconds());
                }
                case OPEN, SOLD_OUT, RELEASE -> phase = "RUNNING";
                case RESULT, ENDED -> phase = "ENDED";
            }
        }
        return new RoundListResponse.Item(
                scale,
                phase,
                opensIn,
                status.participants(),
                bots(round, status.participants()),
                scales.rules(scale).seats());
    }

    /** 열린 라운드가 없으면 0. 대기실 동안에는 목표 경쟁자 수에서 참가자 수를 뺀 값, 정해진 뒤에는 그 값. */
    private int bots(Round round, int participants) {
        if (round == null) {
            return 0;
        }
        return engine.fixedBots(round.id()).orElse(Math.max(0, properties.bots() - participants));
    }
}
