package com.buscard.backend.service;

import com.buscard.backend.domain.BlacklistSource;
import com.buscard.backend.domain.CardChallengeEntity;
import com.buscard.backend.domain.CardEntity;
import com.buscard.backend.domain.HolderSessionEntity;
import com.buscard.backend.domain.Role;
import com.buscard.backend.repo.CardChallengeRepository;
import com.buscard.backend.repo.CardRepository;
import com.buscard.backend.repo.HolderSessionRepository;
import com.buscard.backend.security.CurrentUser;
import com.buscard.backend.security.Hashes;
import com.buscard.common.CardCodec;
import com.buscard.common.CardConstants;
import com.buscard.common.CardIds;
import com.buscard.common.RsaKeys;
import jakarta.servlet.http.HttpServletRequest;
import java.security.PublicKey;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.Optional;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

/**
 * Proofs signed by a card over a backend challenge, with the counter the card reported: holder sessions (the card
 * signs {@code INTERNAL_AUTH P1=01} only after its PIN was verified) and fraud reports (an {@code INTERNAL_AUTH}
 * counter below what the card already reconciled proves a rolled-back or cloned card).
 */
@Service
public class CardAuthService {

    public static final String SESSION_HEADER = "X-Card-Session";
    static final Duration CHALLENGE_LIFETIME = Duration.ofMinutes(2);
    static final Duration SESSION_LIFETIME = Duration.ofMinutes(10);

    public record Challenge(String challengeBase64, Instant expiresAt) {
    }

    public record HolderSession(String token, Instant expiresAt) {
    }

    private final CardRepository cards;
    private final CardChallengeRepository challenges;
    private final HolderSessionRepository sessions;
    private final BlacklistService blacklist;
    private final AuditService audit;
    private final Clock clock;
    private final SecureRandom random = new SecureRandom();

    public CardAuthService(CardRepository cards, CardChallengeRepository challenges, HolderSessionRepository sessions,
                           BlacklistService blacklist, AuditService audit, Clock clock) {
        this.cards = cards;
        this.challenges = challenges;
        this.sessions = sessions;
        this.blacklist = blacklist;
        this.audit = audit;
        this.clock = clock;
    }

    public Challenge issueChallenge(String cardId) {
        return audit.transactional(() -> {
            if (!cards.existsById(cardId)) {
                throw new ApiException(HttpStatus.NOT_FOUND, "Không tìm thấy thẻ: " + cardId);
            }
            Instant now = clock.instant();
            challenges.deleteExpired(now);
            byte[] challenge = new byte[CardConstants.CHALLENGE_LEN];
            random.nextBytes(challenge);
            Instant expiresAt = now.plus(CHALLENGE_LIFETIME);
            challenges.save(new CardChallengeEntity(CardCodec.hex(challenge), cardId, expiresAt));
            return new Challenge(Base64.getEncoder().encodeToString(challenge), expiresAt);
        });
    }

    /** The holder proved the PIN on this card: lets a kiosk see and edit that card's passenger for 10 minutes. */
    public HolderSession openHolderSession(String cardId, String challengeBase64, String signatureBase64,
                                           long txCounter) {
        return audit.audited("HOLDER_SESSION", cardId, (String) null, () -> {
            byte[] challenge = consume(cardId, challengeBase64, HttpStatus.UNPROCESSABLE_ENTITY);
            CardEntity card = cards.findById(cardId).orElseThrow(
                    () -> new ApiException(HttpStatus.NOT_FOUND, "Không tìm thấy thẻ: " + cardId));
            if (!signedByCard(card, challenge, signatureBase64, txCounter, true)) {
                throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "Thẻ không chứng minh được đã nhập đúng PIN");
            }
            if (txCounter < card.getLastTxCounter()) {
                throw new ApiException(HttpStatus.CONFLICT, 
                        "Bộ đếm của thẻ thấp hơn giao dịch đã đối soát (thẻ quay lui)");
            }
            byte[] raw = new byte[32];
            random.nextBytes(raw);
            String token = Base64.getUrlEncoder().withoutPadding().encodeToString(raw);
            Instant expiresAt = clock.instant().plus(SESSION_LIFETIME);
            sessions.deleteExpired(clock.instant());
            sessions.save(new HolderSessionEntity(Hashes.sha256Hex(token), cardId, card.getPassengerId(),
                    CurrentUser.get().username(), loginTokenHash(), expiresAt));
            return new HolderSession(token, expiresAt);
        });
    }

    /** A counter below the reconciled one proves the card was rolled back or cloned. */
    public CardEntity fraudReport(String cardId, String challengeBase64, String signatureBase64, long txCounter,
                                  String reason) {
        return audit.audited("FRAUD_REPORT", cardId, c -> reason, () -> {
            byte[] challenge = consume(cardId, challengeBase64, HttpStatus.UNPROCESSABLE_ENTITY);
            CardEntity card = cards.findForUpdate(cardId).orElseThrow(
                    () -> new ApiException(HttpStatus.NOT_FOUND, "Không tìm thấy thẻ: " + cardId));
            if (!signedByCard(card, challenge, signatureBase64, txCounter, false)
                    || txCounter >= card.getLastTxCounter()) {
                throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY,
                        "Không chứng minh được thẻ bị quay lui (chữ ký hoặc bộ đếm không đúng)");
            }
            blacklist.put(cardId, "Thẻ quay lui: bộ đếm " + txCounter + " < " + card.getLastTxCounter()
                    + "; " + reason, BlacklistSource.FRAUD);
            return card;
        });
    }

    /** For KIOSK, demands a holder session for this card; other roles pass. */
    public void requireCard(String cardId) {
        if (CurrentUser.get().is(Role.KIOSK) && session().filter(s -> s.getCardId().equals(cardId)).isEmpty()) {
            throw new ApiException(HttpStatus.FORBIDDEN, "Cần phiên chủ thẻ (nhập PIN trên thẻ) cho thẻ " + cardId);
        }
    }

    /** For KIOSK, demands a holder session for a card of this passenger; other roles pass. */
    public void requirePassenger(long passengerId) {
        if (CurrentUser.get().is(Role.KIOSK)
                && session().filter(s -> Long.valueOf(passengerId).equals(s.getPassengerId())).isEmpty()) {
            throw new ApiException(HttpStatus.FORBIDDEN, "Cần phiên chủ thẻ (nhập PIN trên thẻ) của hành khách này");
        }
    }

    public boolean hasSessionFor(String cardId) {
        return session().filter(s -> s.getCardId().equals(cardId)).isPresent();
    }

    private Optional<HolderSessionEntity> session() {
        if (!(RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attrs)) {
            return Optional.empty();
        }
        HttpServletRequest request = attrs.getRequest();
        String token = request.getHeader(SESSION_HEADER);
        if (token == null || token.isBlank()) {
            return Optional.empty();
        }
        return sessions.findById(Hashes.sha256Hex(token.trim()))
                .filter(s -> clock.instant().isBefore(s.getExpiresAt()))
                .filter(s -> s.getUsername().equals(CurrentUser.get().username()))
                .filter(s -> s.getAuthTokenHash() != null && s.getAuthTokenHash().equals(loginTokenHash()));
    }

    /** The holder session belongs to the login session (bearer token) that opened it. */
    private static String loginTokenHash() {
        if (!(RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attrs)) {
            return null;
        }
        String header = attrs.getRequest().getHeader(HttpHeaders.AUTHORIZATION);
        return header != null && header.regionMatches(true, 0, "Bearer ", 0, 7)
                ? Hashes.sha256Hex(header.substring(7).trim()) : null;
    }

    /** Single use: the challenge is gone whatever the outcome, so it is deleted in a transaction of its own. */
    private byte[] consume(String cardId, String challengeBase64, HttpStatus failure) {
        byte[] challenge;
        try {
            challenge = Base64.getDecoder().decode(challengeBase64);
        } catch (IllegalArgumentException e) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "challengeBase64: base64 không hợp lệ");
        }
        if (challenge.length != CardConstants.CHALLENGE_LEN
                || audit.independently(() -> challenges.consume(CardCodec.hex(challenge), cardId,
                        clock.instant())) != 1) {
            throw new ApiException(failure, "Thử thách không hợp lệ, đã dùng hoặc đã hết hạn");
        }
        return challenge;
    }

    /** The card's {@code INTERNAL_AUTH} signature over {@code challenge || cardId || counter(4) [|| 01]}. */
    private static boolean signedByCard(CardEntity card, byte[] challenge, String signatureBase64, long counter,
                                        boolean holder) {
        byte[] signature;
        try {
            signature = Base64.getDecoder().decode(signatureBase64);
        } catch (IllegalArgumentException e) {
            return false;
        }
        if (counter < 0 || counter > 0xFFFFFFFFL) {
            return false;
        }
        PublicKey key = RsaKeys.fromBase64(card.getPublicKeyX509());
        byte[] id = CardIds.toBytes(card.getCardId());
        return holder
                ? RsaKeys.verify(key, signature, challenge, id, CardCodec.amount(counter), new byte[] {1})
                : RsaKeys.verify(key, signature, challenge, id, CardCodec.amount(counter));
    }
}
