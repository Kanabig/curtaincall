package io.github.kanabig.curtaincall.reservation.dto;

import io.github.kanabig.curtaincall.reservation.entity.OwnHold;
import java.util.List;

public record OwnHoldsResponse(List<OwnHold> holds) {}
