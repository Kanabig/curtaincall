package io.github.kanabig.curtaincall.user.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/** [USR-5] 닉네임은 2~20자, 앞뒤 공백 없이 글자·숫자·공백·밑줄·하이픈·마침표만 받는다(제어문자·서식 문자 금지). */
public record GuestRequest(
        @NotBlank
        @Size(min = 2, max = 20)
        @Pattern(regexp = "[\\p{L}\\p{N}_.\\-]([\\p{L}\\p{N} _.\\-]*[\\p{L}\\p{N}_.\\-])?")
        String nickname) {}
