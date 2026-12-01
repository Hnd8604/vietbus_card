package com.buscard.desktop.service;

import com.buscard.desktop.net.Api.Route;
import com.buscard.desktop.net.BackendClient;
import com.buscard.desktop.net.BackendException;
import com.buscard.desktop.net.LocalCache;
import java.util.List;

/** Routes and prices with an offline copy. */
public class RouteService {

    private final BackendClient backend;
    private final LocalCache cache;

    public RouteService(BackendClient backend, LocalCache cache) {
        this.backend = backend;
        this.cache = cache;
    }

    public List<Route> refresh() {
        List<Route> routes = backend.routes();
        if (!routes.equals(cache.routes())) {
            cache.saveRoutes(routes);
        }
        return routes;
    }

    public List<Route> refreshOrCached() {
        try {
            return refresh();
        } catch (BackendException e) {
            return cache.routes();
        }
    }

    public List<Route> cached() {
        return cache.routes();
    }

    /** Looks the route up locally, then asks the backend. Null if unknown to both. */
    public Route find(int routeId) {
        Route known = pick(cache.routes(), routeId);
        return known != null ? known : pick(refreshOrCached(), routeId);
    }

    private static Route pick(List<Route> routes, int routeId) {
        return routes.stream().filter(r -> r.routeId() == routeId).findFirst().orElse(null);
    }
}
