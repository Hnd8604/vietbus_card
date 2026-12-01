package com.buscard.desktop.service;

import com.buscard.desktop.net.Api.BlacklistSnapshot;
import com.buscard.desktop.net.BackendClient;
import com.buscard.desktop.net.LocalCache;

/** Blacklist copy used by taps; {@link #refresh()} runs periodically. */
public class BlacklistService {

    private final BackendClient backend;
    private final LocalCache cache;

    public BlacklistService(BackendClient backend, LocalCache cache) {
        this.backend = backend;
        this.cache = cache;
    }

    public void refresh() {
        cache.saveBlacklist(backend.blacklist());
    }

    public boolean contains(String cardId) {
        return cache.blacklist().entries().stream().anyMatch(e -> e.cardId().equals(cardId));
    }

    public boolean isAvailable() {
        return cache.blacklist().downloadedAt() != null;
    }

    public BlacklistSnapshot snapshot() {
        return cache.blacklist();
    }
}
