package com.buscard.backend.api;

import com.buscard.backend.domain.BusRouteEntity;
import com.buscard.backend.domain.RouteStationEntity;
import com.buscard.backend.repo.BusRouteRepository;
import com.buscard.backend.service.ApiException;
import com.buscard.backend.service.FareService;
import com.buscard.backend.service.RouteService;
import com.buscard.common.CardConstants;
import com.buscard.common.CardConstants.Category;
import com.buscard.common.CardConstants.PassType;
import com.buscard.common.CardConstants.RouteMode;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.Comparator;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api")
public class RouteController {

    private final BusRouteRepository routeRepository;
    private final FareService fareService;
    private final RouteService routeService;

    public RouteController(BusRouteRepository routeRepository, FareService fareService, RouteService routeService) {
        this.routeRepository = routeRepository;
        this.fareService = fareService;
        this.routeService = routeService;
    }

    /** Ids are 2 bytes and amounts are bounded by the wallet limit on the card. */
    public record RouteRequest(
            @Min(0) @Max(0xFFFF) int routeId,
            @NotBlank @Size(max = 16) String code,
            @NotBlank @Size(max = 128) String name,
            @NotNull RouteMode mode,
            @Min(0) @Max(CardConstants.MAX_BALANCE) long baseFare,
            @Min(0) @Max(CardConstants.MAX_BALANCE) long farePerStation,
            @Min(0) @Max(CardConstants.MAX_BALANCE) long maxFare,
            @Min(0) @Max(CardConstants.MAX_BALANCE) long monthlyPassPrice,
            @NotNull @Size(min = 2, max = 200) List<@NotNull @Valid StationRequest> stations) {

        RouteService.RouteSpec toSpec() {
            return new RouteService.RouteSpec(code.trim(), name.trim(), mode, baseFare, farePerStation, maxFare,
                    monthlyPassPrice, stations.stream()
                    .map(s -> new RouteService.Station(s.stationId(), s.sequenceOrder(), s.name().trim())).toList());
        }
    }

    public record StationRequest(@Min(1) @Max(0xFFFF) int stationId, @Min(0) int sequenceOrder,
                                 @NotBlank @Size(max = 128) String name) {
    }

    public record StationDto(int stationId, int sequenceOrder, String name) {
        static StationDto from(RouteStationEntity s) {
            return new StationDto(s.getStationId(), s.getSequenceOrder(), s.getName());
        }
    }

    public record RouteDto(int routeId, String code, String name, RouteMode mode,
                           long baseFare, long farePerStation, long maxFare,
                           long monthlyPassPrice, List<StationDto> stations) {
        static RouteDto from(BusRouteEntity r) {
            return new RouteDto(
                    r.getRouteId(),
                    r.getCode(),
                    r.getName(),
                    r.getMode(),
                    r.getBaseFare(),
                    r.getFarePerStation(),
                    r.getMaxFare(),
                    r.getMonthlyPassPrice(),
                    r.getStations().stream()
                            .sorted(Comparator.comparingInt(RouteStationEntity::getSequenceOrder))
                            .map(StationDto::from).toList()
            );
        }
    }

    public record PassPriceDto(PassType type, Integer routeId, Category category, long price) {
    }

    @GetMapping("/routes")
    public List<RouteDto> listRoutes() {
        return routeRepository.findAllByOrderByRouteIdAsc().stream().map(RouteDto::from).toList();
    }

    @PostMapping("/routes")
    public RouteDto create(@Validated @RequestBody RouteRequest req) {
        if (req.routeId() == 0) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "routeId: phải từ 1 đến 65535");
        }
        return RouteDto.from(routeService.create(req.routeId(), req.toSpec()));
    }

    @PutMapping("/routes/{routeId}")
    public RouteDto update(@PathVariable int routeId, @Validated @RequestBody RouteRequest req) {
        return RouteDto.from(routeService.update(routeId, req.toSpec()));
    }

    @DeleteMapping("/routes/{routeId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@PathVariable int routeId) {
        routeService.delete(routeId);
    }

    @GetMapping("/fares/quote")
    public FareService.FareQuote quoteTrip(
            @RequestParam int routeId,
            @RequestParam(defaultValue = "NORMAL") Category category,
            @RequestParam(required = false) Integer fromStationId,
            @RequestParam(required = false) Integer toStationId) {
        return fareService.quoteTrip(routeId, category, fromStationId, toStationId);
    }

    @GetMapping("/passes/pricing")
    public PassPriceDto quotePass(
            @RequestParam PassType type,
            @RequestParam(required = false) Integer routeId,
            @RequestParam(defaultValue = "NORMAL") Category category) {
        long price = fareService.quoteMonthlyPass(type, routeId, category);
        return new PassPriceDto(type, routeId, category, price);
    }
}
