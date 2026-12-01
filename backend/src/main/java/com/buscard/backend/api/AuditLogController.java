package com.buscard.backend.api;

import com.buscard.backend.domain.AuditLogEntity;
import com.buscard.backend.service.AuditService;
import java.time.LocalDate;
import java.time.LocalDateTime;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class AuditLogController {

    private final AuditService audit;

    public AuditLogController(AuditService audit) {
        this.audit = audit;
    }

    public record AuditLogDto(Long id, LocalDateTime time, String username, String role, String action,
                              String target, String detail, boolean success) {
        static AuditLogDto from(AuditLogEntity e) {
            return new AuditLogDto(e.getId(), e.getTime(), e.getUsername(), e.getRole(), e.getAction(),
                    e.getTarget(), e.getDetail(), e.isSuccess());
        }
    }

    @GetMapping("/api/audit-logs")
    public Page<AuditLogDto> list(@RequestParam(required = false) String q,
                                  @RequestParam(required = false) String action,
                                  @RequestParam(required = false) LocalDate from,
                                  @RequestParam(required = false) LocalDate to,
                                  @RequestParam(defaultValue = "0") int page,
                                  @RequestParam(defaultValue = "50") int size) {
        return Page.of(audit.search(q, action, from, to, page, size), AuditLogDto::from);
    }
}
