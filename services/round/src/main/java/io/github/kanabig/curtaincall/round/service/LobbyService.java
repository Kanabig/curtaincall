package io.github.kanabig.curtaincall.round.service;

import io.github.kanabig.curtaincall.round.config.RoundProperties;
import io.github.kanabig.curtaincall.round.domain.Round;
import io.github.kanabig.curtaincall.round.domain.Scale;
import io.github.kanabig.curtaincall.round.repository.LobbyRepository;
import io.github.kanabig.curtaincall.round.repository.RoundRepository;
import java.util.Optional;
import org.springframework.stereotype.Service;

/**
 * [RND-4] 대기실 참가와 참가 확인. 참가만 기록하고, 라운드를 여는 일은 엔진 tick이 한다. 유휴에서 첫 참가가 오면 다음 tick에 대기실이 열린다.
 */
@Service
public class LobbyService {

    private final LobbyRepository lobby;
    private final RoundRepository rounds;
    private final RoundProperties properties;

    public LobbyService(LobbyRepository lobby, RoundRepository rounds, RoundProperties properties) {
        this.lobby = lobby;
        this.rounds = rounds;
        this.properties = properties;
    }

    /** 참가한다. 여러 번 불러도 한 번만 센다. */
    public Status join(long userId, Scale scale) {
        lobby.join(userId, scale);
        return status(scale);
    }

    /** 참가 확인. 참가한 적 없으면 empty. */
    public Optional<Status> heartbeat(long userId, Scale scale) {
        return lobby.touch(userId, scale) ? Optional.of(status(scale)) : Optional.empty();
    }

    /** 이 크기의 대기실에 지금 참가 중인 사용자 수. */
    public int participants(Scale scale) {
        return lobby.countActive(scale, properties.lobby().participantTtl().toMillis());
    }

    /** 현재 라운드와 참가자 수. 열린 라운드가 없으면 유휴이고, 참가자가 있으면 엔진이 곧 대기실을 연다. */
    public Status status(Scale scale) {
        Optional<Round> active = rounds.findActive(scale);
        return new Status(active.orElse(null), participants(scale));
    }

    /** 현재 라운드(없으면 유휴)와 참가자 수. */
    public record Status(Round round, int participants) {
        public boolean idle() {
            return round == null;
        }
    }
}
