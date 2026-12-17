package com.eve.eve.services;

import com.eve.eve.config.EsiProperties;
import com.eve.eve.models.MarketGroupDetail;
import com.eve.eve.models.Item;
import com.eve.eve.models.dto.MarketGroupItemDto;
import com.eve.eve.models.dto.MarketGroupNodeDto;
import com.eve.eve.repositories.ItemRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.Collectors;

/**
 * Backs GET /market/groups. Kept as its own small class rather than a method on
 * ManageMarketInformationService (already near this project's ~300-line class guideline) - this
 * is also a wholly separate read-only concern with no reason to share that class's
 * single-flight-guard state, the same reasoning already documented for ItemHistoryService.
 *
 * ESI gives no single "tree" response for market groups: GET /markets/groups/ returns a flat
 * list of every market_group_id, and GET /markets/groups/{id}/ returns one group's own detail
 * (including its parent_group_id, null/absent for a root group). This class reconstructs the
 * tree by walking those parent_group_id links.
 *
 * Code-review follow-up (2026-11-23): the ~2125 per-group ESI calls now go through the same
 * EsiRateLimiter/EsiCallRetrier infrastructure MarketItemSyncRunner already uses for its bulk
 * sync (HIGH-2/HIGH-3(a) fixes) - see fetchGroupDetail() below - and getGroupTree() itself is now
 * single-flight on a cold/expired cache (HIGH-1 fix), so N concurrent callers hitting a cold
 * cache cost exactly one ~2125-call build, not N.
 */
@Service
public class MarketGroupService {

    private static final Logger log = LoggerFactory.getLogger(MarketGroupService.class);

    // ESI's own market-groups data itself only changes ~daily, so a 24h in-memory cache is
    // enough - no DB persistence (out of scope per the story spec).
    private static final long CACHE_TTL_MILLIS = 24L * 60 * 60 * 1000;
    private static final int ESI_ERROR_LIMITED_STATUS = 420;
    // Variants to re-ask an unnamed group in, after the default "en" (null = no language param).
    private static final java.util.List<String> REFETCH_LANGUAGES = java.util.Arrays.asList("en-us", null);

    private final EsiMarketClient esiMarketClient;
    private final EsiProperties esiProperties;
    private final Supplier<Instant> clock;
    // eve-035: type_id -> English name for the tree's items, from the item master table.
    private final Function<Collection<Integer>, Map<Integer, String>> itemNames;

    private List<MarketGroupNodeDto> cachedTree;
    private Instant cacheBuiltAt;

    @Autowired
    public MarketGroupService(EsiMarketClient esiMarketClient, EsiProperties esiProperties, ItemRepository itemRepository) {
        this(esiMarketClient, esiProperties, Instant::now, typeIds -> namesFromRepository(itemRepository, typeIds));
    }

    MarketGroupService(EsiMarketClient esiMarketClient, EsiProperties esiProperties) {
        this(esiMarketClient, esiProperties, Instant::now);
    }

    // Test seam (Clock/Supplier<Instant>, per this project's "inject/fake the clock rather than
    // sleeping" convention for time-dependent tests): lets MarketGroupServiceTest prove the 24h
    // cache is reused/rebuilt without actually waiting 24 real hours.
    MarketGroupService(EsiMarketClient esiMarketClient, EsiProperties esiProperties, Supplier<Instant> clock) {
        this(esiMarketClient, esiProperties, clock, typeIds -> Map.of());
    }

    MarketGroupService(EsiMarketClient esiMarketClient, EsiProperties esiProperties, Supplier<Instant> clock,
                       Function<Collection<Integer>, Map<Integer, String>> itemNames) {
        this.esiMarketClient = esiMarketClient;
        this.esiProperties = esiProperties;
        this.clock = clock;
        this.itemNames = itemNames;
    }

    private static Map<Integer, String> namesFromRepository(ItemRepository itemRepository, Collection<Integer> typeIds) {
        // findAll, not findAllById: the tree holds ~20k type_ids, close to Postgres' 32767 bind
        // parameter limit for one IN (...) query, while the whole item table is ~54k small rows,
        // read once per 24h tree build.
        Map<Integer, String> names = new HashMap<>();
        for (Item item : itemRepository.findAll()) {
            if (typeIds.contains(item.getType_id())) {
                names.put(item.getType_id(), item.getName());
            }
        }
        return names;
    }

    /**
     * HIGH-1 code-review fix (2026-11-23): synchronized so a cache-check-and-build on a
     * cold/expired cache is single-flight - without this, N concurrent callers hitting a cold
     * cache each used to run their own full ~2125-call buildTree(), N times the ESI load.
     *
     * MEDIUM-5 code-review note (2026-11-23, deliberately deferred): making this single-flight
     * means every 24h cache expiry now costs exactly ONE real caller a ~230s synchronous wait
     * for buildTree() to finish (previously N concurrent callers each separately paid that cost;
     * now only one does, but that one genuinely blocks for the full rebuild). Accepted for this
     * story - a background-refresh / stale-while-revalidate approach (keep serving the stale
     * cachedTree while refreshing asynchronously) is the natural follow-up if a real caller's UX
     * ever needs to avoid this wait. See the eve-022 section of
     * CLAUDE.md for the same note recorded against this card.
     */
    public synchronized List<MarketGroupNodeDto> getGroupTree() {
        Instant now = clock.get();
        if (cachedTree == null || cacheBuiltAt == null
                || Duration.between(cacheBuiltAt, now).toMillis() >= CACHE_TTL_MILLIS) {
            cachedTree = buildTree();
            cacheBuiltAt = now;
        }
        return cachedTree;
    }

    private List<MarketGroupNodeDto> buildTree() {
        // Fresh per build, matching MarketItemSyncRunner.run()'s convention: no rate-limit state
        // persists across builds, since each instance only tracks the live ESI feedback it
        // personally observes during its own calls.
        EsiRateLimiter rateLimiter = new EsiRateLimiter(esiProperties.getConcurrency());
        EsiCallRetrier callRetrier = new EsiCallRetrier(esiProperties.getConcurrency());

        // Code-review RECOMMENDED fix (2026-11-23): this single call used to skip retry/
        // logging/header-recording entirely, unlike every getMarketGroup(id) call below - now
        // routed through the same callWithRetryAndLogging() helper fetchGroupDetail() uses.
        List<Integer> groupIds = callWithRetryAndLogging(
                "fetch market group id list", rateLimiter, callRetrier, esiMarketClient::getMarketGroupIds).body();
        Map<Integer, MarketGroupDetail> detailsById = new LinkedHashMap<>();
        for (Integer groupId : groupIds) {
            MarketGroupDetail detail = fetchGroupDetail(groupId, rateLimiter, callRetrier).body();
            detailsById.put(detail.getMarketGroupId(), detail);
        }

        Map<Integer, List<MarketGroupDetail>> childrenByParentId = new HashMap<>();
        List<MarketGroupDetail> roots = new ArrayList<>();
        for (MarketGroupDetail detail : detailsById.values()) {
            if (detail.getParentGroupId() == null) {
                roots.add(detail);
            } else {
                childrenByParentId.computeIfAbsent(detail.getParentGroupId(), id -> new ArrayList<>()).add(detail);
            }
        }

        // MEDIUM-4 code-review fix (2026-11-23): track every group id actually reached while
        // walking down from a root, so an orphaned (parentGroupId points at a nonexistent group)
        // or cyclic (e.g. self-parented) group - which this forward, root-down walk structurally
        // can never reach - can be logged below instead of silently vanishing from the response.
        Set<Integer> allTypeIds = new HashSet<>();
        for (MarketGroupDetail detail : detailsById.values()) {
            if (detail.getTypeIds() != null) {
                allTypeIds.addAll(detail.getTypeIds());
            }
        }
        Map<Integer, String> namesByTypeId = itemNames.apply(allTypeIds);
        warnIfItemsUnnamed(allTypeIds, namesByTypeId);

        Set<Integer> reachableIds = new HashSet<>();
        List<MarketGroupNodeDto> rootNodes = new ArrayList<>();
        for (MarketGroupDetail root : roots) {
            rootNodes.add(toNode(root, childrenByParentId, reachableIds, namesByTypeId));
        }
        warnIfGroupsUnreachable(detailsById, reachableIds);
        return rootNodes;
    }

    /**
     * Calls esiMarketClient.getMarketGroup(groupId), gated through the shared
     * callWithRetryAndLogging() helper the same way MarketItemSyncRunner.callAndRecordErrorLimit()
     * gates its own per-type_id ESI calls (HIGH-2 fix: shares the same IP-wide ESI error-budget
     * discipline as the bulk sync, instead of hammering ESI blind).
     */
    private EsiResponse<MarketGroupDetail> fetchGroupDetail(int groupId, EsiRateLimiter rateLimiter,
                                                              EsiCallRetrier callRetrier) {
        EsiResponse<MarketGroupDetail> response = callWithRetryAndLogging(
                "fetch market group detail for market_group_id " + groupId,
                rateLimiter, callRetrier, () -> esiMarketClient.getMarketGroup(groupId));
        // eve-035: ESI caches each language variant of a group separately, and a few cached
        // entries have an EMPTY name (live-verified 2026-12-16: group 9 is "" with language=en
        // or none, "Ship Equipment" with en-us; other groups the other way round). Re-ask an
        // unnamed group in the other variants; if it is still empty (2266 is genuinely unnamed
        // in ESI), keep it and log it.
        for (String language : REFETCH_LANGUAGES) {
            if (!isBlank(response.body().getName())) {
                break;
            }
            response = callWithRetryAndLogging("re-fetch unnamed market group " + groupId,
                    rateLimiter, callRetrier, () -> esiMarketClient.getMarketGroup(groupId, language));
        }
        if (isBlank(response.body().getName())) {
            log.warn("Market group {} has no name in any ESI language variant - shown unnamed", groupId);
        }
        return response;
    }

    private static boolean isBlank(String name) {
        return name == null || name.isBlank();
    }

    /**
     * Shared ESI-call wrapper for buildTree()'s two call sites (getMarketGroupIds() and each
     * getMarketGroup(id)): gates every attempt - including retries - through
     * rateLimiter.awaitErrorBudget() (HIGH-2 fix), retries a transient (429/420, or one of
     * EsiCallRetrier's other confirmed-transient statuses) failure via EsiCallRetrier instead of
     * discarding the whole tree build (HIGH-3(a) fix, extended to getMarketGroupIds() per the
     * code-review RECOMMENDED follow-up so that single call is no longer the one inconsistent
     * exception to this discipline), and logs via SLF4J any failure that survives retries before
     * propagating (HIGH-3(b) fix, extended to EsiRateLimitExhaustedException per the LOW-1
     * code-review follow-up) rather than vanishing into Spring's default bodyless 500 -
     * MarketController maps the resulting EsiClientException/EsiRateLimitExhaustedException to a
     * 502 (HIGH-3(c) fix).
     */
    private <T> EsiResponse<T> callWithRetryAndLogging(String failureDescription, EsiRateLimiter rateLimiter,
                                                         EsiCallRetrier callRetrier, EsiCallRetrier.Call<T> rawCall) {
        try {
            EsiResponse<T> response = callRetrier.call(() -> {
                rateLimiter.awaitErrorBudget();
                return rawCall.get();
            }, e -> recordErrorLimitFromException(rateLimiter, e));
            rateLimiter.recordRateLimitHeaders(response.rateLimitHeaders());
            return response;
        } catch (EsiClientException e) {
            recordErrorLimitFromException(rateLimiter, e);
            log.error("Failed to {}", failureDescription, e);
            throw e;
        } catch (EsiRateLimitExhaustedException e) {
            // LOW-1 code-review fix (2026-11-23): this used to pass through uncaught/unlogged -
            // still mapped to a 502 by MarketController, but silently, breaking this method's own
            // documented "failures are logged before propagating" contract.
            log.error("Failed to {}", failureDescription, e);
            throw e;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new RuntimeException("Interrupted while " + failureDescription, e);
        }
    }

    private void recordErrorLimitFromException(EsiRateLimiter rateLimiter, EsiClientException e) {
        if (e.getStatusCode() != null && e.getStatusCode() == ESI_ERROR_LIMITED_STATUS) {
            int resetSeconds = (e.getRateLimitHeaders() != null && e.getRateLimitHeaders().resetSeconds() != null)
                    ? e.getRateLimitHeaders().resetSeconds()
                    : esiProperties.getConcurrency().getDefaultErrorLimitResetSeconds();
            rateLimiter.recordRateLimitHeaders(new EsiRateLimitHeaders(0, resetSeconds));
            return;
        }
        rateLimiter.recordRateLimitHeaders(e.getRateLimitHeaders());
    }

    private MarketGroupNodeDto toNode(MarketGroupDetail detail, Map<Integer, List<MarketGroupDetail>> childrenByParentId,
                                       Set<Integer> reachableIds, Map<Integer, String> namesByTypeId) {
        reachableIds.add(detail.getMarketGroupId());
        List<MarketGroupDetail> childDetails = childrenByParentId.getOrDefault(detail.getMarketGroupId(), List.of());
        List<MarketGroupNodeDto> children = new ArrayList<>();
        for (MarketGroupDetail childDetail : childDetails) {
            children.add(toNode(childDetail, childrenByParentId, reachableIds, namesByTypeId));
        }
        // LOW-6 code-review fix (2026-11-23): wrap in immutable lists so no caller of the cached
        // tree can mutate children/typeIds and corrupt what every other caller/the cache sees.
        List<Integer> typeIds = detail.getTypeIds() != null ? List.copyOf(detail.getTypeIds()) : List.of();
        List<MarketGroupItemDto> items = typeIds.stream()
                .filter(namesByTypeId::containsKey)
                .map(typeId -> new MarketGroupItemDto(typeId, namesByTypeId.get(typeId)))
                .sorted(Comparator.comparing(MarketGroupItemDto::getName))
                .collect(Collectors.toUnmodifiableList());
        return new MarketGroupNodeDto(detail.getMarketGroupId(), detail.getName(), List.copyOf(children), typeIds, items);
    }

    // eve-035: an item with no row in the item master table (the seeder has not reached it yet)
    // is left out of the tree's items - logged, not silently dropped.
    private void warnIfItemsUnnamed(Set<Integer> allTypeIds, Map<Integer, String> namesByTypeId) {
        long unnamed = allTypeIds.stream().filter(typeId -> !namesByTypeId.containsKey(typeId)).count();
        if (unnamed > 0) {
            log.warn("{} of {} market group item(s) have no name in the item master table and are left out "
                    + "of the tree's items until the seeder adds them", unnamed, allTypeIds.size());
        }
    }

    /**
     * MEDIUM-4 code-review fix (2026-11-23): a group unreachable from any root (an orphaned
     * parentGroupId, or a cycle such as a self-parented group) silently disappears from the
     * response - that alone is accepted (ESI data quirks shouldn't hard-fail the whole endpoint,
     * and the response is only ever the reachable tree by definition), but doing so with zero
     * logging would violate this project's anti-silent-failure rule. Logs a WARN, never throws.
     */
    private void warnIfGroupsUnreachable(Map<Integer, MarketGroupDetail> detailsById, Set<Integer> reachableIds) {
        if (reachableIds.size() >= detailsById.size()) {
            return;
        }
        List<Integer> unreachableIds = detailsById.keySet().stream()
                .filter(id -> !reachableIds.contains(id))
                .sorted()
                .collect(Collectors.toList());
        log.warn("{} market group(s) unreachable from any root (orphaned or cyclic parent_group_id "
                + "links) and omitted from the tree: {}", unreachableIds.size(), unreachableIds);
    }
}
