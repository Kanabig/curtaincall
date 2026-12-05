package io.github.kanabig.curtaincall.demobot.service;

/** 좌석 맵에서 봇이 보는 것. 구역 순서(0부터)가 앞쪽일수록 인기가 높은 것으로 본다. */
record SeatInfo(long seatId, int sectionRank) {}
