package com.buscard.backend.api;

import com.buscard.backend.domain.AdminStatus;
import com.buscard.backend.domain.BlacklistEntity;
import com.buscard.backend.domain.CardEntity;
import com.buscard.backend.domain.CardStatus;
import com.buscard.backend.domain.PassengerEntity;
import com.buscard.backend.domain.Role;
import com.buscard.backend.repo.BlacklistRepository;
import com.buscard.backend.repo.PassengerRepository;
import com.buscard.backend.security.CurrentUser;
import com.buscard.backend.service.CardAuthService;
import com.buscard.backend.service.CardService;
import com.buscard.common.CardConstants.CardState;
import com.buscard.common.CardConstants.Category;
import com.buscard.common.CardConstants.LockReason;
import com.buscard.common.CardConstants.PassType;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/cards")
public class CardController {

    private final CardService cardService;
    private final PassengerRepository passengers;
    private final BlacklistRepository blacklist;
    private final CardAuthService cardAuth;

    public CardController(CardService cardService, PassengerRepository passengers, BlacklistRepository blacklist,
                          CardAuthService cardAuth) {
        this.cardService = cardService;
        this.cardAuth = cardAuth;
        this.passengers = passengers;
        this.blacklist = blacklist;
    }

    public record RegisterCardRequest(
            @NotBlank String cardId,
            @NotBlank String publicKeyBase64,
            @NotNull Category category,
            @NotNull LocalDate cardExpiry,
            Long passengerId) {
    }

    public record ReissueRequest(
            @NotBlank String newCardId,
            @NotBlank String publicKeyBase64,
            @NotNull LocalDate cardExpiry,
            @NotBlank @Size(max = 200) String reason) {
    }

    public record LinkPassengerRequest(@NotNull Long passengerId) {
    }

    public record SyncCardRequest(
            @NotNull CardState state,
            @NotNull LockReason lockReason,
            Category category,
            LocalDate cardExpiry) {
    }

    public record CardProof(@NotBlank String challengeBase64, @NotBlank String signatureBase64,
                            @NotNull @Min(0) Long txCounter) {
    }

    public record ChallengeDto(String challengeBase64, LocalDateTime expiresAt) {
    }

    public record HolderSessionDto(String token, LocalDateTime expiresAt) {
    }

    public record FraudReport(@NotBlank String challengeBase64, @NotBlank String signatureBase64,
                              @NotNull @Min(0) Long txCounter, @NotBlank @Size(max = 200) String reason) {
    }

    public record TransferPass(PassType passType, int passRoute, LocalDate passExpiry) {
    }

    public record CardDto(String cardId, Long passengerId, String passengerName, String publicKeyX509,
                          CardState state, LockReason lockReason, AdminStatus adminStatus, CardStatus status,
                          String statusReason, Category category, LocalDate cardExpiry, long balance,
                          PassType passType, int passRoute, LocalDate passExpiry, long lastTxCounter,
                          boolean blacklisted, String replacedBy, String replaces, long pendingTransfer,
                          TransferPass transferPass, boolean categoryPendingOnChip, LocalDateTime issuedAt,
                          LocalDateTime updatedAt) {
    }

    @PostMapping
    public CardDto register(@Validated @RequestBody RegisterCardRequest req) {
        return toDto(cardService.registerCard(req.cardId(), req.publicKeyBase64(), req.category(), req.cardExpiry(),
                req.passengerId()));
    }

    @GetMapping
    public Page<CardDto> list(@RequestParam(required = false) String q,
                              @RequestParam(required = false) CardStatus status,
                              @RequestParam(defaultValue = "0") int page,
                              @RequestParam(defaultValue = "50") int size) {
        org.springframework.data.domain.Page<CardEntity> found = cardService.search(q, status, page, size);
        List<CardEntity> cards = found.getContent();
        Map<Long, PassengerEntity> owners = passengers.findAllById(
                        cards.stream().map(CardEntity::getPassengerId).filter(Objects::nonNull).toList()).stream()
                .collect(Collectors.toMap(PassengerEntity::getId, Function.identity()));
        Map<String, BlacklistEntity> banned = blacklist.findAllById(
                        cards.stream().map(CardEntity::getCardId).toList()).stream()
                .collect(Collectors.toMap(BlacklistEntity::getCardId, Function.identity()));
        return Page.of(found, c -> toDto(c, c.getPassengerId() == null ? null : owners.get(c.getPassengerId()),
                banned.get(c.getCardId())));
    }

    @GetMapping("/{cardId}")
    public CardDto get(@PathVariable String cardId) {
        return toDto(cardService.getCard(cardId));
    }

    @GetMapping("/{cardId}/challenge")
    public ChallengeDto challenge(@PathVariable String cardId) {
        CardAuthService.Challenge c = cardAuth.issueChallenge(cardId);
        return new ChallengeDto(c.challengeBase64(), Times.local(c.expiresAt()));
    }

    @PostMapping("/{cardId}/holder-session")
    public HolderSessionDto holderSession(@PathVariable String cardId, @Validated @RequestBody CardProof req) {
        CardAuthService.HolderSession s = cardAuth.openHolderSession(cardId, req.challengeBase64(),
                req.signatureBase64(), req.txCounter());
        return new HolderSessionDto(s.token(), Times.local(s.expiresAt()));
    }

    @PostMapping("/{cardId}/fraud-report")
    public CardDto fraudReport(@PathVariable String cardId, @Validated @RequestBody FraudReport req) {
        return toDto(cardAuth.fraudReport(cardId, req.challengeBase64(), req.signatureBase64(),
                req.txCounter(), req.reason()));
    }

    @PutMapping("/{cardId}/passenger")
    public CardDto linkPassenger(@PathVariable String cardId, @Validated @RequestBody LinkPassengerRequest req) {
        return toDto(cardService.linkPassenger(cardId, req.passengerId()));
    }

    @PutMapping("/{cardId}/sync")
    public CardDto sync(@PathVariable String cardId, @Validated @RequestBody SyncCardRequest req) {
        return toDto(cardService.syncCard(cardId, req.state(), req.lockReason(), req.category(), req.cardExpiry()));
    }

    @PostMapping("/{cardId}/lock")
    public CardDto lock(@PathVariable String cardId, @Validated @RequestBody ReasonRequest req) {
        return toDto(cardService.lock(cardId, req.reason()));
    }

    @PostMapping("/{cardId}/unlock")
    public CardDto unlock(@PathVariable String cardId, @Validated @RequestBody ReasonRequest req) {
        return toDto(cardService.unlock(cardId, req.reason()));
    }

    @PostMapping("/{cardId}/report-lost")
    public CardDto reportLost(@PathVariable String cardId, @Validated @RequestBody ReasonRequest req) {
        return toDto(cardService.reportLost(cardId, req.reason()));
    }

    @PostMapping("/{cardId}/cancel-lost")
    public CardDto cancelLost(@PathVariable String cardId, @Validated @RequestBody ReasonRequest req) {
        return toDto(cardService.cancelLost(cardId, req.reason()));
    }

    @PostMapping("/{cardId}/revoke")
    public CardDto revoke(@PathVariable String cardId, @Validated @RequestBody ReasonRequest req) {
        return toDto(cardService.revoke(cardId, req.reason()));
    }

    @PostMapping("/{cardId}/reissue")
    public CardDto reissue(@PathVariable String cardId, @Validated @RequestBody ReissueRequest req) {
        return toDto(cardService.reissue(cardId, req.newCardId(), req.publicKeyBase64(), req.cardExpiry(),
                req.reason()));
    }

    private CardDto toDto(CardEntity c) {
        PassengerEntity owner = c.getPassengerId() == null ? null : passengers.findById(c.getPassengerId()).orElse(null);
        return toDto(c, owner, blacklist.findById(c.getCardId()).orElse(null));
    }

    private CardDto toDto(CardEntity c, PassengerEntity owner, BlacklistEntity entry) {
        // a kiosk sees the passenger only while the holder has proved the PIN on this card
        CurrentUser user = CurrentUser.get();
        boolean showOwner = user.is(Role.ADMIN) || user.is(Role.KIOSK) && cardAuth.hasSessionFor(c.getCardId());
        TransferPass transfer = c.getTransferPassType() == null ? null
                : new TransferPass(c.getTransferPassType(), c.getTransferPassRoute(), c.getTransferPassExpiry());
        return new CardDto(c.getCardId(), showOwner ? c.getPassengerId() : null,
                showOwner && owner != null ? owner.getFullName() : null, c.getPublicKeyX509(),
                c.getState(), c.getLockReason(), c.getAdminStatus(), cardService.statusOf(c),
                cardService.statusReason(c, entry), c.getCategory(), c.getCardExpiry(), c.getBalance(),
                c.getPassType(), c.getPassRoute(), c.getPassExpiry(), c.getLastTxCounter(),
                entry != null, c.getReplacedBy(), c.getReplaces(), c.getPendingTransfer(), transfer,
                c.isCategoryPendingOnChip(), Times.local(c.getIssuedAt()), Times.local(c.getUpdatedAt()));
    }
}
