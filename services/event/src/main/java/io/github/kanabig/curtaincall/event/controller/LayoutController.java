package io.github.kanabig.curtaincall.event.controller;

import io.github.kanabig.curtaincall.event.dto.LayoutView;
import io.github.kanabig.curtaincall.event.service.LayoutQueryService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

/** 좌석 템플릿 공개 조회. 회차를 만드는 쪽이 좌석 수와 등급을 읽는다. */
@RestController
public class LayoutController {

    private final LayoutQueryService layouts;

    public LayoutController(LayoutQueryService layouts) {
        this.layouts = layouts;
    }

    @GetMapping("/api/v1/layouts/{key}")
    public LayoutView get(@PathVariable String key) {
        return layouts.get(key);
    }
}
