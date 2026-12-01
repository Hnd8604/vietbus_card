package com.buscard.backend.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;
import java.time.LocalDateTime;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

/** A ride derived from a card's signed tap records. The id is that of the boarding transaction. */
@Entity
@Table(name = "trips", indexes = {
        @Index(name = "ix_trip_card", columnList = "card_id"),
        @Index(name = "ix_trip_time", columnList = "board_time")
})
public class TripEntity {

    @Id
    private Long id;

    @Column(name = "card_id", nullable = false, length = 16)
    private String cardId;

    @Column(name = "route_id", nullable = false)
    private int routeId;

    @Column(name = "board_station", nullable = false)
    private int boardStation;

    @Column(name = "board_time", nullable = false)
    private LocalDateTime boardTime;

    @Column(name = "alight_station")
    private Integer alightStation;

    @Column(name = "alight_time")
    private LocalDateTime alightTime;

    private Integer stops;

    @Column(nullable = false)
    private long fare;

    @Column(nullable = false)
    private long penalty;

    @Column(name = "pass_used", nullable = false)
    private boolean passUsed;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(nullable = false, length = 20)
    private TripStatus status;

    protected TripEntity() {
    }

    public TripEntity(Long id, String cardId) {
        this.id = id;
        this.cardId = cardId;
    }

    /** Resets this trip to its state right after boarding. */
    public void board(int route, int station, LocalDateTime time, long boardFare, boolean pass, TripStatus newStatus) {
        this.routeId = route;
        this.boardStation = station;
        this.boardTime = time;
        this.alightStation = null;
        this.alightTime = null;
        this.stops = null;
        this.fare = boardFare;
        this.penalty = 0;
        this.passUsed = pass;
        this.status = newStatus;
    }

    public void alight(int station, LocalDateTime time, Integer stopCount, long alightFare, boolean pass) {
        this.alightStation = station;
        this.alightTime = time;
        this.stops = stopCount;
        this.fare = alightFare;
        this.passUsed = pass;
        this.status = TripStatus.COMPLETED;
    }

    public void markUnclosed(long charged) {
        this.penalty = charged;
        this.status = TripStatus.UNCLOSED;
    }

    public Long getId() {
        return id;
    }

    public String getCardId() {
        return cardId;
    }

    public int getRouteId() {
        return routeId;
    }

    public int getBoardStation() {
        return boardStation;
    }

    public LocalDateTime getBoardTime() {
        return boardTime;
    }

    public Integer getAlightStation() {
        return alightStation;
    }

    public LocalDateTime getAlightTime() {
        return alightTime;
    }

    public Integer getStops() {
        return stops;
    }

    public long getFare() {
        return fare;
    }

    public long getPenalty() {
        return penalty;
    }

    public boolean isPassUsed() {
        return passUsed;
    }

    public TripStatus getStatus() {
        return status;
    }
}
