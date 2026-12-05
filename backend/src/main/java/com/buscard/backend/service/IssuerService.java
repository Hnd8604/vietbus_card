package com.buscard.backend.service;

import com.buscard.backend.domain.CardEntity;
import com.buscard.backend.domain.CardStatus;
import com.buscard.backend.domain.IssuerKeyEntity;
import com.buscard.backend.domain.Role;
import com.buscard.backend.repo.CardRepository;
import com.buscard.backend.repo.IssuerKeyRepository;
import com.buscard.backend.security.CurrentUser;
import com.buscard.backend.security.KeyVault;
import com.buscard.common.CardCodec;
import com.buscard.common.CardConstants;
import com.buscard.common.CardConstants.CardState;
import com.buscard.common.CardConstants.PassType;
import com.buscard.common.CardIds;
import com.buscard.common.IssuerAuthority;
import com.buscard.common.RsaKeys;
import jakarta.annotation.PostConstruct;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.PrivateKey;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.time.Clock;
import java.time.DateTimeException;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Base64;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

/** Quản lý cặp khóa RSA-1024 của bên phát hành và ký các chuỗi thử thách APDU cần bên phát hành cho phép. */
@Service
public class IssuerService {

    public static final long TOP_UP_MIN = 1_000;
    public static final long TOP_UP_MAX = 5_000_000;
    public static final String PURPOSE_TRANSFER = "TRANSFER";

    private static final Logger log = LoggerFactory.getLogger(IssuerService.class);
    private static final String DEFAULT_KEY_ID = "DEFAULT";
    private static final Map<Integer, String> ISSUER_COMMANDS = Map.of(
            CardConstants.INS_UNBLOCK_PIN, "UNBLOCK_PIN",
            CardConstants.INS_TOP_UP, "TOP_UP",
            CardConstants.INS_SET_STATUS, "SET_STATUS",
            CardConstants.INS_UPDATE_PARAMS, "UPDATE_PARAMS",
            CardConstants.INS_ACTIVATE, "ACTIVATE",
            CardConstants.INS_BUY_PASS, "BUY_PASS"
    );
    /** Một lần mua hoặc gia hạn vé tháng cộng thêm tối đa chừng này ngày. */
    static final int PASS_DAYS = 30;
    private static final Duration PAYLOAD_CLOCK_TOLERANCE = Duration.ofMinutes(5);

    private final IssuerKeyRepository keyRepository;
    private final CardRepository cardRepository;
    private final CardService cardService;
    private final BlacklistService blacklist;
    private final TopUpVoucherService vouchers;
    private final FareService fares;
    private final AuditService audit;
    private final KeyVault vault;
    private final Clock clock;

    private RSAPublicKey publicKey;
    private PrivateKey privateKey;

    public IssuerService(IssuerKeyRepository keyRepository, CardRepository cardRepository, CardService cardService,
                         BlacklistService blacklist, TopUpVoucherService vouchers, FareService fares, AuditService audit,
                         KeyVault vault, Clock clock) {
        this.keyRepository = keyRepository;
        this.cardRepository = cardRepository;
        this.cardService = cardService;
        this.blacklist = blacklist;
        this.vouchers = vouchers;
        this.fares = fares;
        this.audit = audit;
        this.vault = vault;
        this.clock = clock;
    }

    @PostConstruct
    public void initKeys() {
        IssuerKeyEntity entity = keyRepository.findById(DEFAULT_KEY_ID).orElseGet(() -> {
            KeyPair kp = RsaKeys.generate1024();
            return keyRepository.save(new IssuerKeyEntity(DEFAULT_KEY_ID, RsaKeys.toBase64(kp.getPublic()),
                    vault.seal(DEFAULT_KEY_ID, kp.getPrivate().getEncoded()), Instant.now()));
        });
        byte[] pkcs8;
        if (KeyVault.isSealed(entity.getPrivateKeyPkcs8())) {
            pkcs8 = vault.open(DEFAULT_KEY_ID, entity.getPrivateKeyPkcs8());
        } else {
            pkcs8 = Base64.getDecoder().decode(entity.getPrivateKeyPkcs8());
            entity.setPrivateKeyPkcs8(vault.seal(DEFAULT_KEY_ID, pkcs8));
            keyRepository.save(entity);
            log.info("Da ma hoa khoa rieng issuer dang luu o dang ro");
        }
        this.publicKey = (RSAPublicKey) RsaKeys.fromBase64(entity.getPublicKeyX509());
        this.privateKey = decodePrivateKey(pkcs8);
    }

    public RSAPublicKey getPublicKey() {
        return publicKey;
    }

    public String getPublicKeyBase64() {
        return RsaKeys.toBase64(publicKey);
    }

    /**
     * Ký {@code challenge(16) || cardId(16) || INS(1) || payload} cho một thẻ đã đăng ký, nếu vai trò của bên gọi và
     * trạng thái thẻ cho phép. Một TOP_UP đã ký để lại một phiếu
     * mà bản ghi của nó sau này phải khớp. Cả chữ ký lẫn lần từ chối đều được ghi nhật ký.
     */
    public byte[] signCommand(String cardId, int ins, byte[] challenge, byte[] payload, String purpose) {
        return audit.audited("ISSUER_SIGN", cardId, describe(ins, payload, purpose), () -> {
            authorize(cardId, ins, challenge, payload, purpose);
            return IssuerAuthority.withKey(privateKey).sign(challenge, CardIds.toBytes(cardId), ins, payload);
        });
    }

    private void authorize(String cardId, int ins, byte[] challenge, byte[] payload, String purpose) {
        boolean transfer = PURPOSE_TRANSFER.equals(purpose);
        authorizeRole(ins, transfer);
        if (challenge.length != CardConstants.CHALLENGE_LEN) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "challengeBase64 phải đủ 16 byte");
        }
        if (!ISSUER_COMMANDS.containsKey(ins)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "Lệnh issuer không hỗ trợ: 0x" + Integer.toHexString(ins));
        }
        if (!validPayload(ins, payload)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "payloadBase64 không đúng định dạng của lệnh");
        }
        if (transfer && ins != CardConstants.INS_TOP_UP && ins != CardConstants.INS_BUY_PASS) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "purpose TRANSFER chỉ dùng với TOP_UP hoặc BUY_PASS");
        }
        CardEntity card = cardRepository.findForUpdate(cardId).orElseThrow(
                () -> new ApiException(HttpStatus.NOT_FOUND, "Không tìm thấy thẻ: " + cardId));
        if (CurrentUser.get().is(Role.TERMINAL)
                && (payload[0] != CardState.LOCKED.code || !blacklist.contains(cardId))) {
            throw new ApiException(HttpStatus.FORBIDDEN, "Máy quẹt chỉ được khóa thẻ trong danh sách đen");
        }
        if (ins == CardConstants.INS_UPDATE_PARAMS && CurrentUser.get().is(Role.KIOSK)) {
            requireCategoryCatchUp(card, payload);
        }
        if (ins == CardConstants.INS_TOP_UP) {
            long amount = CardCodec.readAmount(payload, 0);
            authorizeTopUp(card, amount, transfer);
            requireNotAhead(topUpTime(payload));
            vouchers.issue(cardId, amount, topUpTime(payload), transfer);
        } else if (ins == CardConstants.INS_BUY_PASS) {
            authorizeBuyPass(card, payload, transfer);
        } else if (card.getAdminStatus().isTerminal() && !disablesCard(ins, payload)) {
            throw new ApiException(HttpStatus.CONFLICT,
                    "Thẻ đã " + card.getAdminStatus() + ", chỉ được khóa hoặc thu hồi trên chip");
        }
    }

    private static void authorizeRole(int ins, boolean transfer) {
        CurrentUser user = CurrentUser.get();
        boolean allowed = switch (user.role()) {
            case ADMIN -> true;
            case KIOSK -> (ins == CardConstants.INS_TOP_UP || ins == CardConstants.INS_BUY_PASS
                    || ins == CardConstants.INS_UPDATE_PARAMS) && !transfer;
            case TERMINAL -> ins == CardConstants.INS_SET_STATUS;
            case PASSENGER -> false;
            case null -> false;
        };
        if (!allowed) {
            throw new ApiException(HttpStatus.FORBIDDEN, "Vai trò " + user.roleName() + " không được ký lệnh này");
        }
    }

    /** Máy bán vé chỉ được đưa đối tượng trên chip về khớp với backend, không đụng đến hạn thẻ. */
    private static void requireCategoryCatchUp(CardEntity card, byte[] payload) {
        boolean catchUp = card.isCategoryPendingOnChip()
                && payload[0] == card.getCategory().code
                && validDate(payload, 1) && card.getCardExpiry().equals(CardCodec.readDate(payload, 1));
        if (!catchUp) {
            throw new ApiException(HttpStatus.FORBIDDEN,
                    "Máy bán vé chỉ được ghi đối tượng " + card.getCategory() + " đang chờ cập nhật lên chip");
        }
    }

    /** Thẻ tin vào ngày trong payload, nên lần mua hoặc nạp tiền không được ghi ngày ở tương lai. */
    private void requireNotAhead(LocalDateTime payloadTime) {
        if (payloadTime.isAfter(LocalDateTime.now(clock).plus(PAYLOAD_CLOCK_TOLERANCE))) {
            throw new ApiException(HttpStatus.CONFLICT, "Thời điểm trong lệnh muộn hơn giờ máy chủ quá 5 phút");
        }
    }

    private void requireUsable(CardEntity card, String what) {
        CardStatus status = cardService.statusOf(card);
        if (status != CardStatus.ACTIVE) {
            throw new ApiException(HttpStatus.CONFLICT, "Thẻ không hoạt động (" + status + "), không thể " + what);
        }
        if (blacklist.contains(card.getCardId())) {
            throw new ApiException(HttpStatus.CONFLICT, "Thẻ trong danh sách đen, không thể " + what);
        }
    }

    /**
     * Payload: passType(1) route(2) newExpiry(4) price(4) dateTime(6). Giá phải là giá backend cho
     * đối tượng backend của thẻ, và hạn dùng được cộng thêm tối đa 30 ngày vào vé tháng đã đối soát cùng loại và
     * tuyến nếu vé còn hạn, nếu không thì cộng vào ngày trong payload. Vé tháng của thẻ bị thay thế được chuyển miễn phí.
     */
    private void authorizeBuyPass(CardEntity card, byte[] payload, boolean transfer) {
        requireUsable(card, "mua vé tháng");
        PassType type = PassType.of(payload[0]);
        int route = CardCodec.readU16(payload, 1);
        LocalDate expiry = CardCodec.readDate(payload, 3);
        long price = CardCodec.readAmount(payload, 7);
        LocalDateTime time = CardCodec.readDateTime(payload, 11);
        requireNotAhead(time);
        if (type == PassType.INTERLINE && route != 0) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "Vé liên tuyến phải có route 0");
        }
        if (transfer) {
            boolean owed = price == 0 && type == card.getTransferPassType()
                    && Integer.valueOf(route).equals(card.getTransferPassRoute())
                    && expiry.equals(card.getTransferPassExpiry());
            if (!owed) {
                throw new ApiException(HttpStatus.CONFLICT, "Vé chuyển phải đúng vé tháng của thẻ cũ, giá 0");
            }
        } else {
            long expected = fares.quoteMonthlyPass(type, route, card.getCategory());
            if (price != expected) {
                throw new ApiException(HttpStatus.CONFLICT,
                        "Giá vé tháng phải là " + expected + " đ theo đối tượng " + card.getCategory());
            }
            LocalDate today = time.toLocalDate();
            boolean renews = card.getPassType() == type && card.getPassRoute() == route
                    && card.getPassExpiry() != null && !card.getPassExpiry().isBefore(today);
            LocalDate latest = (renews ? card.getPassExpiry() : today).plusDays(PASS_DAYS);
            if (!expiry.isAfter(today) || expiry.isAfter(latest)) {
                throw new ApiException(HttpStatus.CONFLICT, "Hạn vé mới phải sau ngày mua và không quá " + latest);
            }
        }
        vouchers.issuePass(card.getCardId(), price, time, transfer, type, route, expiry);
    }

    private void authorizeTopUp(CardEntity card, long amount, boolean transfer) {
        requireUsable(card, "nạp tiền");
        if (transfer) {
            if (card.getPendingTransfer() <= 0 || amount != card.getPendingTransfer()) {
                throw new ApiException(HttpStatus.CONFLICT,
                        "Số tiền chuyển phải đúng bằng " + card.getPendingTransfer() + " đ");
            }
        } else if (amount < TOP_UP_MIN || amount > TOP_UP_MAX) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "Số tiền nạp phải từ 1.000 đến 5.000.000 đ");
        }
    }

    private static boolean validPayload(int ins, byte[] p) {
        return switch (ins) {
            case CardConstants.INS_TOP_UP -> p.length == 10 && topUpTime(p) != null;
            case CardConstants.INS_SET_STATUS -> p.length == 1 && (p[0] == CardState.ACTIVE.code
                    || p[0] == CardState.LOCKED.code || p[0] == CardState.REVOKED.code);
            case CardConstants.INS_UPDATE_PARAMS -> p.length == 5;
            case CardConstants.INS_UNBLOCK_PIN -> p.length > 1 && p.length == (p[0] & 0xFF) + 1;
            case CardConstants.INS_ACTIVATE -> p.length == 0;
            case CardConstants.INS_BUY_PASS -> p.length == 17
                    && (p[0] == PassType.SINGLE_ROUTE.code || p[0] == PassType.INTERLINE.code)
                    && validDate(p, 3) && dateTime(p, 11) != null;
            default -> false;
        };
    }

    /** Ngày giờ trong payload, hoặc null nếu không phải ngày có thật. */
    private static LocalDateTime topUpTime(byte[] payload) {
        return dateTime(payload, 4);
    }

    private static LocalDateTime dateTime(byte[] payload, int offset) {
        try {
            return CardCodec.readDateTime(payload, offset);
        } catch (DateTimeException e) {
            return null;
        }
    }

    private static boolean validDate(byte[] payload, int offset) {
        try {
            return CardCodec.readDate(payload, offset) != null;
        } catch (DateTimeException e) {
            return false;
        }
    }

    private static boolean disablesCard(int ins, byte[] payload) {
        return ins == CardConstants.INS_SET_STATUS && payload[0] != CardState.ACTIVE.code;
    }

    /** Nội dung nhật ký. Không bao giờ chứa chính payload: UNBLOCK_PIN mang theo PIN. */
    private static String describe(int ins, byte[] payload, String purpose) {
        String text = ISSUER_COMMANDS.getOrDefault(ins, "INS 0x" + Integer.toHexString(ins));
        if (ins == CardConstants.INS_TOP_UP && payload.length >= 4) {
            text += " " + CardCodec.readAmount(payload, 0) + " đ";
        } else if (ins == CardConstants.INS_BUY_PASS && payload.length == 17 && (payload[0] == 1 || payload[0] == 2)) {
            text += " " + PassType.of(payload[0]) + " tuyến " + CardCodec.readU16(payload, 1) + ", "
                    + CardCodec.readAmount(payload, 7) + " đ";
        } else if (ins == CardConstants.INS_SET_STATUS && payload.length == 1) {
            text += " " + payload[0];
        }
        return purpose == null || purpose.isBlank() ? text : text + " (" + purpose + ")";
    }

    private static PrivateKey decodePrivateKey(byte[] pkcs8) {
        try {
            return KeyFactory.getInstance("RSA").generatePrivate(new PKCS8EncodedKeySpec(pkcs8));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Corrupt issuer private key", e);
        }
    }
}
