package com.weepwood.imgapi.dto.req;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import java.util.List;

/** 只接受上架号或明确的病案号、上架号对，不自动推断编号种类。 */
public record ArchiveBoxLookupRequest(
        @NotNull @Size(min = 1, max = 200) List<@NotNull @Valid Item> items) {
    private static final String CODE = "[^\\s\\p{Z}\\p{Cc},，]{1,64}";

    public record Item(@Pattern(regexp = CODE) String bah, @NotBlank @Pattern(regexp = CODE) String sjh) {}
}
