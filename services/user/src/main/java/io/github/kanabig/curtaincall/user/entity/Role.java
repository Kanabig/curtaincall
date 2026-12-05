package io.github.kanabig.curtaincall.user.entity;

public enum Role {
    USER,
    ADMIN,
    /** 닉네임만으로 입장한 사용자. 이메일·비밀번호가 없다. */
    GUEST
}
