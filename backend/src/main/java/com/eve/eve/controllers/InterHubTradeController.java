package com.eve.eve.controllers;

import com.eve.eve.models.dto.ErrorResponseDto;
import com.eve.eve.models.dto.InterHubItemHistoryDto;
import com.eve.eve.models.dto.InterHubTradesPageDto;
import com.eve.eve.services.InterHubTradeBuilder;
import com.eve.eve.services.InterHubTradeQuery;
import com.eve.eve.services.InterHubTradeService;
import com.eve.eve.services.InvalidProfitQueryException;
import com.eve.eve.services.UnknownHubException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.CrossOrigin;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/**
 * eve-037: the Inter-Hub Trading page's API. A controller of its own so MarketController's
 * @WebMvcTest classes don't all need another @MockBean.
 */
@RestController
@CrossOrigin
@RequestMapping("/market/inter-hub")
public class InterHubTradeController {

    private static final int MAX_PAGE_SIZE = 100;

    private final InterHubTradeService interHubTradeService;
    private final InterHubTradeBuilder interHubTradeBuilder;

    public InterHubTradeController(InterHubTradeService interHubTradeService, InterHubTradeBuilder interHubTradeBuilder) {
        this.interHubTradeService = interHubTradeService;
        this.interHubTradeBuilder = interHubTradeBuilder;
    }

    @GetMapping
    public InterHubTradesPageDto getTrades(@RequestParam String from,
                                           @RequestParam String to,
                                           @RequestParam(defaultValue = "0") int page,
                                           @RequestParam(defaultValue = "20") int size,
                                           @RequestParam(required = false) String q,
                                           @RequestParam(required = false) String sort,
                                           @RequestParam(required = false) String order,
                                           @RequestParam(required = false) Double instantProfitPctMin,
                                           @RequestParam(required = false) Double instantProfitPctMax,
                                           @RequestParam(required = false) Double orderProfitPctMin,
                                           @RequestParam(required = false) Double orderProfitPctMax,
                                           @RequestParam(required = false) Double fromTurnoverMin,
                                           @RequestParam(required = false) Double fromTurnoverMax,
                                           @RequestParam(required = false) Double toTurnoverMin,
                                           @RequestParam(required = false) Double toTurnoverMax,
                                           @RequestParam(defaultValue = "true") boolean hideJunk) {
        if (page < 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "page must not be negative");
        }
        if (size < 1) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "size must be at least 1");
        }
        InterHubTradeQuery query = new InterHubTradeQuery(q, instantProfitPctMin, instantProfitPctMax,
                orderProfitPctMin, orderProfitPctMax, fromTurnoverMin, fromTurnoverMax,
                toTurnoverMin, toTurnoverMax, hideJunk);
        return interHubTradeService.getTrades(from, to, page, Math.min(size, MAX_PAGE_SIZE), sort, order, query);
    }

    @GetMapping("/items/{type_id}/history")
    public InterHubItemHistoryDto getHistory(@PathVariable("type_id") Integer typeId,
                                                    @RequestParam String from,
                                                    @RequestParam String to,
                                                    @RequestParam(defaultValue = "30") int days) {
        return interHubTradeService.getHistory(typeId, from, to, days, interHubTradeBuilder.today());
    }

    @ExceptionHandler(InvalidProfitQueryException.class)
    public ResponseEntity<ErrorResponseDto> handleInvalidQuery(InvalidProfitQueryException ex) {
        return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(new ErrorResponseDto(ex.getMessage()));
    }

    @ExceptionHandler(UnknownHubException.class)
    public ResponseEntity<ErrorResponseDto> handleUnknownHub(UnknownHubException ex) {
        return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(new ErrorResponseDto(ex.getMessage()));
    }
}
