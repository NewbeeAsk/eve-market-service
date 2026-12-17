package com.eve.eve.services;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.ResponseStatus;

/**
 * Thrown when GetItemProfits receives an unrecognized {@code sort} value or an
 * {@code order} value other than "asc"/"desc" (case-insensitive). Annotated so
 * Spring's default exception resolver maps it to 400 Bad Request without the
 * service depending on a web-layer exception type.
 */
@ResponseStatus(HttpStatus.BAD_REQUEST)
public class InvalidProfitQueryException extends RuntimeException {
    public InvalidProfitQueryException(String message) {
        super(message);
    }
}
