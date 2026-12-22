package com.tomato.live.common;

import java.util.List;

/** The single error body used by every endpoint, including authentication failures. */
public record ApiError(Body error) {
    public record Body(String code, String message, List<Detail> details, String requestId) {}
    public record Detail(String field, String issue) {}

    public static ApiError of(String code, String message, List<Detail> details) {
        return new ApiError(new Body(code, message, details, RequestIdFilter.current()));
    }
}
