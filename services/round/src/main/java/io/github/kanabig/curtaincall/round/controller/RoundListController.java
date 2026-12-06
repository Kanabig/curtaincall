package io.github.kanabig.curtaincall.round.controller;

import io.github.kanabig.curtaincall.round.dto.RoundListResponse;
import io.github.kanabig.curtaincall.round.service.RoundView;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 입장 전에 규모별 현재 라운드를 본다. gateway 공개 경로라 로그인 없이 부르며 사용자 식별 정보는 담지 않는다. */
@RestController
@RequestMapping("/api/v1/rounds")
public class RoundListController {

    private final RoundView view;

    public RoundListController(RoundView view) {
        this.view = view;
    }

    @GetMapping
    public RoundListResponse list() {
        return view.list();
    }
}
