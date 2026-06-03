package com.devrag.common;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import org.jspecify.annotations.Nullable;

public record QueryRequest(@NotBlank String query, @Nullable @Min(1) @Max(50) Integer topK) {}
