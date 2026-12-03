package com.buscard.backend.domain;

import com.buscard.common.CardConstants.RouteMode;
import jakarta.persistence.CollectionTable;
import jakarta.persistence.Column;
import jakarta.persistence.ElementCollection;
import jakarta.persistence.Embeddable;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

/**
 * One configuration of a route's fares and stops, in force from {@code effectiveFrom} until the next version of the
 * same route, or until {@code deletedAt} when the route was deleted while this version was current.
 */
@Entity
@Table(name = "route_versions", indexes = @Index(name = "ix_route_version_route", columnList = "route_id"))
public class RouteVersionEntity {

    /** A stop and its position along the route. */
    @Embeddable
    public static class Stop {

        @Column(name = "station_id", nullable = false)
        private int stationId;

        @Column(name = "sequence_order", nullable = false)
        private int sequenceOrder;

        protected Stop() {
        }

        public Stop(int stationId, int sequenceOrder) {
            this.stationId = stationId;
            this.sequenceOrder = sequenceOrder;
        }

        public int getStationId() {
            return stationId;
        }

        public int getSequenceOrder() {
            return sequenceOrder;
        }
    }

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "route_id", nullable = false)
    private int routeId;

    @Column(name = "effective_from", nullable = false)
    private Instant effectiveFrom;

    @Column(name = "deleted_at")
    private Instant deletedAt;

    /** The route code of this version; null for versions stored before codes were kept. */
    @Column(length = 16)
    private String code;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(nullable = false, length = 16)
    private RouteMode mode;

    @Column(name = "base_fare", nullable = false)
    private long baseFare;

    @Column(name = "fare_per_station", nullable = false)
    private long farePerStation;

    @Column(name = "max_fare", nullable = false)
    private long maxFare;

    @Column(name = "monthly_pass_price", nullable = false)
    private long monthlyPassPrice;

    @ElementCollection(fetch = FetchType.EAGER)
    @CollectionTable(name = "route_version_stops", joinColumns = @JoinColumn(name = "version_id"))
    private List<Stop> stops = new ArrayList<>();

    protected RouteVersionEntity() {
    }

    public RouteVersionEntity(BusRouteEntity route, Instant effectiveFrom) {
        this.routeId = route.getRouteId();
        this.effectiveFrom = effectiveFrom;
        this.code = route.getCode();
        this.mode = route.getMode();
        this.baseFare = route.getBaseFare();
        this.farePerStation = route.getFarePerStation();
        this.maxFare = route.getMaxFare();
        this.monthlyPassPrice = route.getMonthlyPassPrice();
        route.getStations().forEach(s -> stops.add(new Stop(s.getStationId(), s.getSequenceOrder())));
    }

    public Long getId() {
        return id;
    }

    public int getRouteId() {
        return routeId;
    }

    public Instant getEffectiveFrom() {
        return effectiveFrom;
    }

    public Instant getDeletedAt() {
        return deletedAt;
    }

    public void setDeletedAt(Instant deletedAt) {
        this.deletedAt = deletedAt;
    }

    public String getCode() {
        return code;
    }

    public RouteMode getMode() {
        return mode;
    }

    public long getBaseFare() {
        return baseFare;
    }

    public long getFarePerStation() {
        return farePerStation;
    }

    public long getMaxFare() {
        return maxFare;
    }

    public long getMonthlyPassPrice() {
        return monthlyPassPrice;
    }

    public List<Stop> getStops() {
        return stops;
    }
}
