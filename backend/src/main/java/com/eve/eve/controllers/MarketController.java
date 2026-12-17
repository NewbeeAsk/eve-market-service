package com.eve.eve.controllers;

import com.eve.eve.config.EsiProperties;
// eve-041: only used by the commented-out manual sync endpoints below.
// import com.eve.eve.models.SyncTriggerType;
import com.eve.eve.models.dto.ErrorResponseDto;
import com.eve.eve.models.dto.HubDto;
import com.eve.eve.models.dto.ItemHistoryPointDto;
import com.eve.eve.models.dto.MarketHistoryPointDto;
import com.eve.eve.models.dto.ItemProfitsPageDto;
import com.eve.eve.models.dto.MarketGroupNodeDto;
import com.eve.eve.models.dto.OrderBookDto;
import com.eve.eve.models.dto.SyncRunsPageDto;
import com.eve.eve.models.dto.SyncStatusDto;
// import com.eve.eve.models.dto.SyncTriggerResponseDto; // eve-041: manual sync disabled
import com.eve.eve.services.EsiClientException;
import com.eve.eve.services.EsiRateLimitExhaustedException;
import com.eve.eve.services.InvalidProfitQueryException;
import com.eve.eve.services.ItemHistoryService;
import com.eve.eve.services.ItemOrderBookService;
import com.eve.eve.services.MarketHistoryService;
import com.eve.eve.services.ManageMarketInformationService;
import com.eve.eve.services.MarketGroupService;
import com.eve.eve.services.UnknownHubException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.CrossOrigin;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
// import org.springframework.web.bind.annotation.PostMapping; // eve-041: manual sync disabled
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;

@CrossOrigin
@RestController
@RequestMapping("/market")
public class MarketController {
    private static final int MAX_PROFITS_PAGE_SIZE = 100;

    ManageMarketInformationService manageMarketInformationService;
    ItemHistoryService itemHistoryService;
    MarketGroupService marketGroupService;
    ItemOrderBookService itemOrderBookService;
    MarketHistoryService marketHistoryService;
    @Autowired
    public MarketController(ManageMarketInformationService manageMarketInformationService,
                             ItemHistoryService itemHistoryService,
                             MarketGroupService marketGroupService,
                             ItemOrderBookService itemOrderBookService,
                             MarketHistoryService marketHistoryService) {
        this.manageMarketInformationService = manageMarketInformationService;
        this.itemHistoryService = itemHistoryService;
        this.marketGroupService = marketGroupService;
        this.itemOrderBookService = itemOrderBookService;
        this.marketHistoryService = marketHistoryService;
    }

    @GetMapping
    public List<Integer> getMarket() {
        return manageMarketInformationService.GetRegionsList();
    }

    // eve-034 increment 2: the frontend's hub selector reads this instead of hardcoding a second
    // copy of EsiProperties.hubs (Anti-Duplication) - same single-source-of-truth reasoning as
    // why ItemDetailPage.js's hardcoded "The Forge" region name is being replaced in this same
    // increment. Only slug/displayName are exposed (see HubDto's Javadoc for why).
    @GetMapping("/hubs")
    public List<HubDto> getHubs() {
        return manageMarketInformationService.GetHubs();
    }

    // eve-041: manual sync is disabled - syncs run only on the schedule (SchedulingConfiguration,
    // 00/06/12/18 UTC). Both sync-starting endpoints (GET /market/items and POST /market/sync) are
    // kept commented out so they can be restored together with the frontend "Sync now" button.
    // GET /market/sync/status and /market/sync/history stay: they only read, and scheduled runs
    // are recorded in the same history.
    /*
    // Routes through the same single-flight guard as POST /market/sync: GetItemIdList() is the
    // same underlying operation, so this must never be reachable unguarded (see
    // ManageMarketInformationService.tryStartSync). No hub query param here (unlike POST
    // /market/sync below) - this endpoint is an already-flagged cleanup candidate, out of
    // eve-034's scope to extend; it keeps defaulting to "jita" exactly as before.
    @GetMapping("/items")
    public ResponseEntity<SyncTriggerResponseDto> getItems() {
        return triggerSync(EsiProperties.DEFAULT_HUB_SLUG, SyncTriggerType.MANUAL);
    }

    // An unknown hub slug is validated downstream, inside
    // ManageMarketInformationService.TryStartSync (it already needs EsiProperties to resolve the
    // Hub object MarketItemSyncRunner.run(hub) requires) - its UnknownHubException is caught by
    // this controller's handler below, same as every other validation exception here.
    @PostMapping("/sync")
    public ResponseEntity<SyncTriggerResponseDto> postSync(@RequestParam(defaultValue = EsiProperties.DEFAULT_HUB_SLUG) String hub) {
        return triggerSync(hub, SyncTriggerType.MANUAL);
    }

    private ResponseEntity<SyncTriggerResponseDto> triggerSync(String hub, SyncTriggerType triggerType) {
        boolean started = manageMarketInformationService.TryStartSync(hub, triggerType);
        if (started) {
            return ResponseEntity.status(HttpStatus.ACCEPTED).body(new SyncTriggerResponseDto("started"));
        }
        return ResponseEntity.status(HttpStatus.CONFLICT).body(new SyncTriggerResponseDto("already_running"));
    }
    */

    @GetMapping("/sync/status")
    public SyncStatusDto getSyncStatus() {
        return manageMarketInformationService.GetSyncStatus();
    }

    @GetMapping("/sync/history")
    public SyncRunsPageDto getSyncHistory(@RequestParam(defaultValue = "0") int page,
                                           @RequestParam(defaultValue = "20") int size) {
        if (page < 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "page must not be negative");
        }
        if (size < 1) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "size must be at least 1");
        }
        int cappedSize = Math.min(size, MAX_PROFITS_PAGE_SIZE);
        return manageMarketInformationService.GetSyncHistory(page, cappedSize);
    }

    @GetMapping("/profits")
    public ItemProfitsPageDto getProfits(@RequestParam(defaultValue = "0") int page,
                                          @RequestParam(defaultValue = "20") int size,
                                          @RequestParam(required = false) String q,
                                          @RequestParam(required = false) String sort,
                                          @RequestParam(required = false) String order,
                                          @RequestParam(required = false) Double buyPriceMin,
                                          @RequestParam(required = false) Double buyPriceMax,
                                          @RequestParam(required = false) Double sellPriceMin,
                                          @RequestParam(required = false) Double sellPriceMax,
                                          @RequestParam(required = false) Double spreadPercentMin,
                                          @RequestParam(required = false) Double spreadPercentMax,
                                          @RequestParam(required = false) Double cashFlowMin,
                                          @RequestParam(required = false) Double cashFlowMax,
                                          @RequestParam(defaultValue = EsiProperties.DEFAULT_HUB_SLUG) String hub) {
        if (page < 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "page must not be negative");
        }
        if (size < 1) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "size must be at least 1");
        }
        // An unknown hub slug is validated downstream, inside GetItemProfits itself (see its
        // Javadoc) - its UnknownHubException is caught by this controller's handler below.
        int cappedSize = Math.min(size, MAX_PROFITS_PAGE_SIZE);
        return manageMarketInformationService.GetItemProfits(page, cappedSize, q, sort, order,
                buyPriceMin, buyPriceMax, sellPriceMin, sellPriceMax,
                spreadPercentMin, spreadPercentMax, cashFlowMin, cashFlowMax, hub);
    }

    @GetMapping("/items/{type_id}/history")
    public List<ItemHistoryPointDto> getItemHistory(@PathVariable("type_id") Integer typeId,
                                                      @RequestParam(defaultValue = "7") int days,
                                                      @RequestParam(defaultValue = EsiProperties.DEFAULT_HUB_SLUG) String hub) {
        if (days < 1) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "days must be at least 1");
        }
        // An unknown hub slug is validated downstream, inside ItemHistoryService.getHistory
        // itself - its UnknownHubException is caught by this controller's handler below.
        return itemHistoryService.getHistory(typeId, days, hub);
    }

    @GetMapping("/groups")
    public List<MarketGroupNodeDto> getGroups() {
        return marketGroupService.getGroupTree();
    }

    // eve-023: live, on-demand order book for one item - not persisted, not routed through the
    // sync job's single-flight guard or rate limiters (see ItemOrderBookService's class comment).
    // An unknown/never-traded type_id returns 200 with both lists empty, not 404 - same
    // possibly-sparse-data precedent as GET /market/items/{type_id}/history (eve-015).
    @GetMapping("/items/{type_id}/orders")
    public OrderBookDto getItemOrders(@PathVariable("type_id") Integer typeId,
                                      @RequestParam(defaultValue = EsiProperties.DEFAULT_HUB_SLUG) String hub) {
        return itemOrderBookService.getOrderBook(typeId, hub);
    }

    // eve-035: ESI's own daily history for the hub's region (about 13 months deep), for the
    // Market page's price chart - unlike /items/{type_id}/history above, which reads this app's
    // own sync snapshots. An unknown hub is a 400 via the UnknownHubException handler below.
    @GetMapping("/items/{type_id}/market-history")
    public List<MarketHistoryPointDto> getItemMarketHistory(@PathVariable("type_id") Integer typeId,
                                                            @RequestParam(defaultValue = EsiProperties.DEFAULT_HUB_SLUG) String hub,
                                                            @RequestParam(defaultValue = "365") int days) {
        if (days < 1) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "days must be at least 1");
        }
        return marketHistoryService.getHistory(typeId, hub, days);
    }

    // Spring's default error handling drops exception messages from the response body
    // (server.error.include-message defaults to "never"), so without this handler a 400 from
    // GetItemProfits' validation (bad sort/order, or a min>max range) reaches the client with no
    // indication of what was wrong. Narrowly scoped to this one exception type rather than
    // flipping server.error.include-message globally, which would leak messages for every error.
    @ExceptionHandler(InvalidProfitQueryException.class)
    public ResponseEntity<ErrorResponseDto> handleInvalidProfitQuery(InvalidProfitQueryException ex) {
        return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(new ErrorResponseDto(ex.getMessage()));
    }

    // eve-034: an unrecognized hub query param (POST /market/sync, GET /market/profits,
    // GET /market/items/{type_id}/history) must 400 with a message naming the valid slugs,
    // matching this controller's existing InvalidProfitQueryException handler's convention.
    @ExceptionHandler(UnknownHubException.class)
    public ResponseEntity<ErrorResponseDto> handleUnknownHub(UnknownHubException ex) {
        return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(new ErrorResponseDto(ex.getMessage()));
    }

    // HIGH-3(c) code-review fix (2026-11-23): without this, an EsiClientException escaping
    // MarketGroupService.getGroupTree() (e.g. after EsiCallRetrier's retries are exhausted)
    // reached the client as Spring's default bodyless 500, with no indication anything
    // ESI-related failed. 502 (Bad Gateway): this server failed because an upstream dependency -
    // ESI - failed, not because of a bug in this request itself.
    //
    // Nit fix (2026-11-23): message generalized from a market-groups-specific wording to a
    // generic one, since this handler is controller-wide and could eventually apply to a
    // different route's ESI call, not just this one.
    //
    // Also-noted fix (2026-11-23): also catches EsiRateLimitExhaustedException, which
    // rateLimiter.awaitErrorBudget() throws when the error budget never recovers - previously
    // unmapped here, so it fell through to a bare bodyless 500 instead of this same clean 502.
    @ExceptionHandler({EsiClientException.class, EsiRateLimitExhaustedException.class})
    public ResponseEntity<ErrorResponseDto> handleEsiClientException(RuntimeException ex) {
        return ResponseEntity.status(HttpStatus.BAD_GATEWAY)
                .body(new ErrorResponseDto("Upstream ESI request failed: " + ex.getMessage()));
    }
}
