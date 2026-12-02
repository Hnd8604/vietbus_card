package com.buscard.desktop.net;

import com.buscard.desktop.net.Api.BlacklistEntry;
import com.buscard.desktop.net.Api.BlacklistSnapshot;
import com.buscard.desktop.net.Api.Card;
import com.buscard.desktop.net.Api.Route;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/** Data that lets a terminal keep working offline, plus drafts of unfinished card issuance. */
public class LocalCache {

    /** What an interrupted issuance needs to continue but the chip does not store. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record IssueDraft(String cardId, Long passengerId, String replacesCardId, String reason) {
    }

    private final JsonFile<List<Route>> routes;
    private final JsonFile<Map<String, Card>> cards;
    private final JsonFile<BlacklistSnapshot> blacklist;
    private final JsonFile<Map<String, IssueDraft>> drafts;

    private final Set<String> warnings = ConcurrentHashMap.newKeySet();

    /** Cache updates that failed; taps go on, but the operator must see it. */
    public List<String> warnings() {
        return List.copyOf(warnings);
    }

    public void warn(String message) {
        warnings.add(message);
    }

    public LocalCache(Path dir) {
        // Corrupt cache content is simply downloaded again.
        routes = new JsonFile<>(dir.resolve("routes_cache.json"),
                t -> t.constructCollectionType(List.class, Route.class), List::of, w -> { });
        cards = new JsonFile<>(dir.resolve("cards_cache.json"),
                t -> t.constructMapType(HashMap.class, String.class, Card.class), HashMap::new, w -> { });
        blacklist = new JsonFile<>(dir.resolve("blacklist_cache.json"),
                t -> t.constructType(BlacklistSnapshot.class), () -> new BlacklistSnapshot(null, List.of()), w -> { });
        drafts = new JsonFile<>(dir.resolve("issue_drafts.json"),
                t -> t.constructMapType(HashMap.class, String.class, IssueDraft.class), HashMap::new, w -> { });
    }

    public List<Route> routes() {
        return routes.read();
    }

    public void saveRoutes(List<Route> list) {
        routes.update(old -> list);
    }

    public Card card(String cardId) {
        return cards.read().get(cardId);
    }

    public void saveCard(Card card) {
        Card kept = card.withoutPassenger();
        if (kept.equals(card(card.cardId()))) {
            return;
        }
        cards.update(old -> {
            Map<String, Card> map = new HashMap<>(old);
            map.put(card.cardId(), kept);
            return map;
        });
    }

    /** The backend now holds {@code counter} of the card: an offline terminal must not recover it again. */
    public void delivered(String cardId, long counter) {
        Card cached = card(cardId);
        if (cached != null && cached.lastTxCounter() < counter) {
            saveCard(cached.withLastTxCounter(counter));
        }
    }

    public BlacklistSnapshot blacklist() {
        return blacklist.read();
    }

    public void saveBlacklist(List<BlacklistEntry> entries) {
        blacklist.update(old -> new BlacklistSnapshot(LocalDateTime.now(), List.copyOf(entries)));
    }

    /** Applies what an online lookup just told about one card to the cached list. */
    public void markBlacklisted(String cardId, boolean blacklisted) {
        boolean known = blacklist().entries().stream().anyMatch(e -> e.cardId().equals(cardId));
        if (known == blacklisted) {
            return;
        }
        blacklist.update(old -> {
            List<BlacklistEntry> entries = new ArrayList<>(old.entries());
            entries.removeIf(e -> e.cardId().equals(cardId));
            if (blacklisted) {
                entries.add(new BlacklistEntry(cardId, "Backend báo thẻ bị chặn", null, null, null));
            }
            return new BlacklistSnapshot(old.downloadedAt(), entries);
        });
    }

    public IssueDraft draft(String cardId) {
        return drafts.read().get(cardId);
    }

    public void saveDraft(IssueDraft draft) {
        drafts.update(old -> {
            Map<String, IssueDraft> map = new HashMap<>(old);
            map.put(draft.cardId(), draft);
            return map;
        });
    }

    public void removeDraft(String cardId) {
        if (draft(cardId) == null) {
            return;
        }
        drafts.update(old -> {
            Map<String, IssueDraft> map = new HashMap<>(old);
            map.remove(cardId);
            return map;
        });
    }
}
