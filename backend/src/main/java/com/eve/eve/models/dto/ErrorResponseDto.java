package com.eve.eve.models.dto;

import lombok.Getter;

// Field is named "message", not "error": Spring Boot's default error body (DefaultErrorAttributes)
// always includes an "error" key (the HTTP reason phrase, e.g. "Bad Request") but omits "message"
// entirely while server.error.include-message stays at its default "never". Naming this field
// "error" would make a 400 from this DTO indistinguishable, by key, from Spring's default 400 body.
public class ErrorResponseDto {
    @Getter String message;

    public ErrorResponseDto(String message) {
        this.message = message;
    }

    public ErrorResponseDto() {}
}
