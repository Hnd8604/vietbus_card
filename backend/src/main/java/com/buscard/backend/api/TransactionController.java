package com.buscard.backend.api;

import com.buscard.backend.domain.TransactionEntity;
import com.buscard.backend.service.TransactionService;
import com.buscard.common.CardConstants.PassType;
import com.buscard.common.CardConstants.TxType;
import jakarta.validation.constraints.NotBlank;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/transactions")
public class TransactionController {

    private final TransactionService transactionService;

    public TransactionController(TransactionService transactionService) {
        this.transactionService = transactionService;
    }

    public record RecordTxRequest(
            @NotBlank String rawBase64,
            @NotBlank String signatureBase64,
            PassType passType,
            Integer passRoute,
            LocalDate passExpiry) {
    }

    public record TxDto(Long id, String cardId, long txCounter, TxType txType, long amount, long balanceAfter,
                        int routeId, int stationId, LocalDateTime txTime, int flags, boolean verified,
                        String anomaly, LocalDateTime recordedAt) {
        static TxDto from(TransactionEntity t) {
            return new TxDto(t.getId(), t.getCardId(), t.getTxCounter(), t.getTxType(), t.getAmount(),
                    t.getBalanceAfter(), t.getRouteId(), t.getStationId(), t.getTxTime(), t.getFlags(),
                    t.isVerified(), t.getAnomaly(), Times.local(t.getRecordedAt()));
        }
    }

    @PostMapping
    public TxDto record(@Validated @RequestBody RecordTxRequest req) {
        return TxDto.from(transactionService.recordTransaction(req.rawBase64(), req.signatureBase64(),
                req.passType(), req.passRoute(), req.passExpiry()));
    }

    @GetMapping
    public Page<TxDto> list(@RequestParam(required = false) String cardId,
                            @RequestParam(required = false) TxType type,
                            @RequestParam(required = false) LocalDate from,
                            @RequestParam(required = false) LocalDate to,
                            @RequestParam(defaultValue = "false") boolean anomaly,
                            @RequestParam(defaultValue = "0") int page,
                            @RequestParam(defaultValue = "50") int size) {
        return Page.of(transactionService.search(cardId, type, from, to, anomaly, page, size), TxDto::from);
    }

    @GetMapping("/card/{cardId}")
    public List<TxDto> listByCard(@PathVariable String cardId) {
        return transactionService.listByCard(cardId).stream().map(TxDto::from).toList();
    }
}
