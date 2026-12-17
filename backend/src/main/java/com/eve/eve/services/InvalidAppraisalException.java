package com.eve.eve.services;

/** eve-043: the pasted appraisal text cannot be valued (empty or too long); mapped to 400. */
public class InvalidAppraisalException extends RuntimeException {
    public InvalidAppraisalException(String message) {
        super(message);
    }
}
