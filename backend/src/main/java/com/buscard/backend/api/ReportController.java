package com.buscard.backend.api;

import com.buscard.backend.service.ReportService;
import java.time.LocalDate;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/reports")
public class ReportController {

    private final ReportService reports;

    public ReportController(ReportService reports) {
        this.reports = reports;
    }

    @GetMapping("/ridership")
    public List<ReportService.Ridership> ridership(@RequestParam(required = false) LocalDate from,
                                                   @RequestParam(required = false) LocalDate to,
                                                   @RequestParam(required = false) Integer routeId) {
        return reports.ridership(from, to, routeId);
    }

    @GetMapping("/revenue")
    public List<ReportService.Revenue> revenue(@RequestParam(required = false) LocalDate from,
                                               @RequestParam(required = false) LocalDate to,
                                               @RequestParam(required = false) Integer routeId) {
        return reports.revenue(from, to, routeId);
    }

    @GetMapping("/summary")
    public ReportService.Summary summary(@RequestParam(required = false) LocalDate from,
                                         @RequestParam(required = false) LocalDate to) {
        return reports.summary(from, to);
    }
}
