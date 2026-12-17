package com.eve.eve.controllers;

import com.eve.eve.config.EsiProperties;
import com.eve.eve.models.dto.AppraisalDto;
import com.eve.eve.models.dto.AppraisalRequestDto;
import com.eve.eve.models.dto.ErrorResponseDto;
import com.eve.eve.services.AppraisalService;
import com.eve.eve.services.InvalidAppraisalException;
import com.eve.eve.services.UnknownHubException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.CrossOrigin;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * eve-043: the Appraisal page's API. POST, not GET: the pasted list can be far longer than a URL
 * allows. A controller of its own so MarketController's @WebMvcTest classes don't all need
 * another @MockBean.
 */
@RestController
@CrossOrigin
@RequestMapping("/market/appraisal")
public class AppraisalController {

    private static final Logger log = LoggerFactory.getLogger(AppraisalController.class);

    private final AppraisalService appraisalService;

    public AppraisalController(AppraisalService appraisalService) {
        this.appraisalService = appraisalService;
    }

    @PostMapping
    public AppraisalDto appraise(@RequestBody AppraisalRequestDto request) {
        String hub = request.hub() == null || request.hub().isBlank() ? EsiProperties.DEFAULT_HUB_SLUG : request.hub();
        return appraisalService.appraise(hub, request.text());
    }

    @ExceptionHandler({InvalidAppraisalException.class, UnknownHubException.class})
    public ResponseEntity<ErrorResponseDto> handleBadRequest(RuntimeException ex) {
        log.warn("Appraisal rejected: {}", ex.getMessage());
        return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(new ErrorResponseDto(ex.getMessage()));
    }
}
