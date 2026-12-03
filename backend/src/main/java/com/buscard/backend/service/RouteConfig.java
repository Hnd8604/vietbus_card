package com.buscard.backend.service;

import com.buscard.backend.domain.BusRouteEntity;
import com.buscard.backend.domain.RouteVersionEntity;
import com.buscard.common.CardConstants.RouteMode;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/** A route's fare policy and stops, either as configured now or as one version of its history. */
public record RouteConfig(int routeId, RouteMode mode, long baseFare, long farePerStation, long maxFare,
                          long monthlyPassPrice, Map<Integer, Integer> sequenceByStation) {

    public RouteConfig {
        sequenceByStation = Collections.unmodifiableMap(new LinkedHashMap<>(sequenceByStation));
    }

    static RouteConfig of(BusRouteEntity r) {
        Map<Integer, Integer> stops = new LinkedHashMap<>();
        r.getStations().forEach(s -> stops.put(s.getStationId(), s.getSequenceOrder()));
        return new RouteConfig(r.getRouteId(), r.getMode(), r.getBaseFare(), r.getFarePerStation(), r.getMaxFare(),
                r.getMonthlyPassPrice(), stops);
    }

    static RouteConfig of(RouteVersionEntity v) {
        Map<Integer, Integer> stops = new LinkedHashMap<>();
        v.getStops().forEach(s -> stops.put(s.getStationId(), s.getSequenceOrder()));
        return new RouteConfig(v.getRouteId(), v.getMode(), v.getBaseFare(), v.getFarePerStation(), v.getMaxFare(),
                v.getMonthlyPassPrice(), stops);
    }

    boolean hasStation(int stationId) {
        return sequenceByStation.containsKey(stationId);
    }

    Set<Integer> stations() {
        return sequenceByStation.keySet();
    }

    boolean distance() {
        return mode == RouteMode.DISTANCE;
    }
}
