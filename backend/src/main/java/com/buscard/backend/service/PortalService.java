package com.buscard.backend.service;

import com.buscard.backend.domain.CardEntity;
import com.buscard.backend.domain.PassengerEntity;
import com.buscard.backend.domain.TransactionEntity;
import com.buscard.backend.domain.TripEntity;
import com.buscard.backend.repo.CardRepository;
import com.buscard.backend.repo.PassengerRepository;
import com.buscard.backend.repo.TransactionRepository;
import com.buscard.backend.security.AuthService;
import com.buscard.backend.security.CurrentUser;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import org.springframework.data.domain.Page;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Cổng hành khách: chỉ đọc dữ liệu các thẻ của chính hành khách đang đăng nhập, cộng với tự báo mất. Không thao tác
 * nào ở đây đổi số dư, vé tháng hay bộ đếm: những thứ đó chỉ đi theo bản ghi có chữ ký thẻ.
 */
@Service
public class PortalService {

    /** Ngưỡng cảnh báo số dư thấp, giống máy bán vé và máy quẹt. */
    public static final long LOW_BALANCE = 20_000;

    private final CardRepository cards;
    private final PassengerRepository passengers;
    private final TransactionRepository transactions;
    private final TransactionService transactionService;
    private final TripService tripService;
    private final CardService cardService;
    private final AuthService authService;
    private final AuditService audit;

    public PortalService(CardRepository cards, PassengerRepository passengers, TransactionRepository transactions,
                         TransactionService transactionService, TripService tripService, CardService cardService,
                         AuthService authService, AuditService audit) {
        this.cards = cards;
        this.passengers = passengers;
        this.transactions = transactions;
        this.transactionService = transactionService;
        this.tripService = tripService;
        this.cardService = cardService;
        this.authService = authService;
        this.audit = audit;
    }

    @Transactional(readOnly = true)
    public PassengerEntity passenger() {
        return passengers.findById(passengerId()).orElseThrow(
                () -> new ApiException(HttpStatus.NOT_FOUND, "Không tìm thấy hồ sơ hành khách"));
    }

    /** Mọi thẻ từng gắn với hành khách, kể cả thẻ cũ đã được thay thế, thẻ mới nhất trước. */
    @Transactional(readOnly = true)
    public List<CardEntity> cards() {
        return cards.findByPassengerId(passengerId()).stream()
                .sorted((a, b) -> b.getIssuedAt().compareTo(a.getIssuedAt()))
                .toList();
    }

    /** Bản ghi đã đối soát mới nhất của thẻ: số dư hiển thị đúng tới thời điểm này. */
    @Transactional(readOnly = true)
    public Optional<TransactionEntity> lastRecord(String cardId) {
        return transactions.findFirstByCardIdOrderByTxCounterDesc(cardId);
    }

    @Transactional(readOnly = true)
    public Page<TransactionEntity> transactions(String cardId, LocalDate from, LocalDate to, int page, int size) {
        ownCard(cardId);
        return transactionService.search(cardId, null, from, to, false, page, size);
    }

    /** Chuyến của một thẻ, hoặc của mọi thẻ của hành khách khi không chỉ định. */
    @Transactional(readOnly = true)
    public Page<TripEntity> trips(String cardId, LocalDate from, LocalDate to, int page, int size) {
        List<String> ids = cardId == null || cardId.isBlank()
                ? cards.findByPassengerId(passengerId()).stream().map(CardEntity::getCardId).toList()
                : List.of(ownCard(cardId).getCardId());
        return tripService.searchCards(ids, from, to, page, size);
    }

    /**
     * Hành khách mất thẻ thì không còn thẻ và PIN để chứng minh, nên xác nhận bằng mật khẩu tài khoản. Thẻ bị khóa
     * và vào danh sách đen ngay; hủy báo mất phải ra quầy.
     */
    public CardEntity reportLost(String cardId, String password, String reason) {
        ownCard(cardId);
        try {
            authService.confirmPassword(password);
        } catch (ApiException e) {
            audit.independently(() -> {
                audit.record("PORTAL_REPORT_LOST", cardId, e.getMessage(), false);
                return null;
            });
            throw e;
        }
        String why = reason == null || reason.isBlank() ? "" : ": " + reason.trim();
        return cardService.reportLost(cardId, "Hành khách tự báo mất qua tài khoản" + why);
    }

    /** Thẻ của người khác trả 404 như thẻ không tồn tại, để không dò được mã thẻ. */
    private CardEntity ownCard(String cardId) {
        Long me = passengerId();
        return cards.findById(cardId).filter(c -> me.equals(c.getPassengerId())).orElseThrow(
                () -> new ApiException(HttpStatus.NOT_FOUND, "Không tìm thấy thẻ: " + cardId));
    }

    private static Long passengerId() {
        Long id = CurrentUser.get().passengerId();
        if (id == null) {
            throw new ApiException(HttpStatus.FORBIDDEN, "Tài khoản không gắn với hành khách nào");
        }
        return id;
    }
}
