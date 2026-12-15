package io.github.kanabig.curtaincall.round.controller;

import io.github.kanabig.curtaincall.common.web.error.BusinessException;
import io.github.kanabig.curtaincall.round.domain.Scale;
import io.github.kanabig.curtaincall.round.dto.LobbyResponse;
import io.github.kanabig.curtaincall.round.error.RoundErrorCode;
import io.github.kanabig.curtaincall.round.service.LobbyService;
import io.github.kanabig.curtaincall.round.service.RoundView;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** [RND-4] 사용자 ID는 gateway가 검증해 넘기는 {@code X-User-Id}다. 규모를 생략하면 {@code SMALL}이다. */
@RestController
@RequestMapping("/api/v1/rounds/lobby")
public class LobbyController {

    private final LobbyService lobby;
    private final RoundView view;

    public LobbyController(LobbyService lobby, RoundView view) {
        this.lobby = lobby;
        this.view = view;
    }

    /** 대기실에 참가한다. 이미 참가했으면 확인 시각만 갱신한다. */
    @PostMapping("/join")
    public LobbyResponse join(
            @RequestHeader("X-User-Id") long userId, @RequestParam(defaultValue = "SMALL") Scale scale) {
        return view.lobby(scale, lobby.join(userId, scale));
    }

    /** 참가 확인. 참가하지 않은 사용자는 409다. */
    @PostMapping("/heartbeat")
    public LobbyResponse heartbeat(
            @RequestHeader("X-User-Id") long userId, @RequestParam(defaultValue = "SMALL") Scale scale) {
        return lobby.heartbeat(userId, scale)
                .map(status -> view.lobby(scale, status))
                .orElseThrow(() -> new BusinessException(RoundErrorCode.NOT_JOINED));
    }
}
