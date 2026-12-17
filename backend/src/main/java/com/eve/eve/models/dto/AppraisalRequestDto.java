package com.eve.eve.models.dto;

/** eve-043: POST /market/appraisal's body - the hub slug and the text pasted from the game. */
public record AppraisalRequestDto(String hub, String text) {
}
