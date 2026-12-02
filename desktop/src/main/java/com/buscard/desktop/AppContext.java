package com.buscard.desktop;

import com.buscard.desktop.card.CardSlotManager;
import com.buscard.desktop.net.BackendClient;
import com.buscard.desktop.net.LocalCache;
import com.buscard.desktop.net.OfflineTxQueue;
import com.buscard.desktop.service.AdminService;
import com.buscard.desktop.service.BackgroundSync;
import com.buscard.desktop.service.BlacklistService;
import com.buscard.desktop.service.CardVerifier;
import com.buscard.desktop.service.CardWorkspace;
import com.buscard.desktop.service.KioskService;
import com.buscard.desktop.service.ProfileService;
import com.buscard.desktop.service.RouteService;
import com.buscard.desktop.service.TerminalService;
import com.buscard.desktop.service.TransactionService;
import java.nio.file.Path;

/** Wires the services together. {@code dataDir} holds simulated cards, caches and the offline queue. */
public final class AppContext implements AutoCloseable {

    public final BackendClient backend;
    public final CardSlotManager slots;
    public final OfflineTxQueue queue;
    public final LocalCache cache;
    public final TransactionService transactions;
    public final BlacklistService blacklist;
    public final RouteService routes;
    public final CardWorkspace workspace;
    public final ProfileService profiles;
    public final KioskService kiosk;
    public final TerminalService terminal;
    public final AdminService admin;
    public final BackgroundSync sync;

    public AppContext(String backendUrl, Path dataDir) {
        backend = new BackendClient(backendUrl);
        slots = new CardSlotManager(dataDir);
        queue = new OfflineTxQueue(dataDir);
        cache = new LocalCache(dataDir);
        transactions = new TransactionService(backend, queue, cache);
        blacklist = new BlacklistService(backend, cache);
        routes = new RouteService(backend, cache);
        CardVerifier verifier = new CardVerifier(backend, cache, blacklist, queue);
        workspace = new CardWorkspace(backend::clearHolderSession);
        slots.addListener(workspace);
        profiles = new ProfileService(backend, workspace, verifier);
        kiosk = new KioskService(backend, verifier, transactions, workspace);
        terminal = new TerminalService(backend, verifier, transactions, routes);
        admin = new AdminService(backend, cache, verifier, transactions, profiles);
        sync = new BackgroundSync(backend, transactions, blacklist, routes, cache);
    }

    @Override
    public void close() {
        sync.close();
        slots.eject();
    }
}
