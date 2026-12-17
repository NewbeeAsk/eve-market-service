package com.eve.eve.services;

import com.eve.eve.config.EsiProperties;

import java.util.List;
import java.util.stream.Collectors;

/**
 * Thrown when a {@code hub} query/path param does not match any of EsiProperties' configured
 * hubs (eve-034). Mirrors InvalidProfitQueryException's pattern (a plain RuntimeException,
 * mapped to 400 by MarketController) rather than a web-layer type, so services stay decoupled
 * from Spring MVC.
 */
public class UnknownHubException extends RuntimeException {
    public UnknownHubException(String hubSlug, List<EsiProperties.Hub> validHubs) {
        super("Unknown hub '" + hubSlug + "' - must be one of " + validHubs.stream()
                .map(EsiProperties.Hub::getSlug)
                .collect(Collectors.joining(", ")));
    }
}
