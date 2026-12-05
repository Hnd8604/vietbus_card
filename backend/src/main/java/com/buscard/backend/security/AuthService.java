package com.buscard.backend.security;

import com.buscard.backend.domain.AuthTokenEntity;
import com.buscard.backend.domain.UserEntity;
import com.buscard.backend.repo.AuthTokenRepository;
import com.buscard.backend.repo.HolderSessionRepository;
import com.buscard.backend.repo.UserRepository;
import com.buscard.backend.service.ApiException;
import com.buscard.backend.service.AuditService;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.Optional;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/** Phát hành và kiểm tra bearer token dạng mờ; xác nhận và đổi mật khẩu của chính tài khoản đang đăng nhập. */
@Service
public class AuthService {

    public static final Duration TOKEN_LIFETIME = Duration.ofHours(12);

    public record Session(String token, UserEntity user, Instant expiresAt) {
    }

    private final UserRepository users;
    private final AuthTokenRepository tokens;
    private final HolderSessionRepository holderSessions;
    private final PasswordEncoder passwordEncoder;
    private final LoginThrottle throttle;
    private final AuditService audit;
    private final TransactionTemplate tx;
    private final Clock clock;
    private final SecureRandom random = new SecureRandom();
    /** Dùng để so sánh khi tên đăng nhập không tồn tại, để thời gian phản hồi không làm lộ tài khoản nào có thật. */
    private final String dummyHash;

    public AuthService(UserRepository users, AuthTokenRepository tokens, HolderSessionRepository holderSessions,
                       PasswordEncoder passwordEncoder, LoginThrottle throttle, AuditService audit,
                       TransactionTemplate tx, Clock clock) {
        this.users = users;
        this.tokens = tokens;
        this.holderSessions = holderSessions;
        this.passwordEncoder = passwordEncoder;
        this.throttle = throttle;
        this.audit = audit;
        this.tx = tx;
        this.clock = clock;
        this.dummyHash = passwordEncoder.encode("no-such-user");
    }

    public Session login(String rawUsername, String password) {
        String username = PasswordPolicy.normalizeUsername(rawUsername);
        if (!throttle.tryAttempt(username)) {
            audit.recordAs(username, "-", "LOGIN_LOCKED", username, "Đăng nhập khi đang bị khóa tạm", false);
            throw new ApiException(HttpStatus.TOO_MANY_REQUESTS,
                    "Đăng nhập sai quá nhiều lần, vui lòng thử lại sau 5 phút");
        }
        Optional<UserEntity> user = users.findById(username);
        boolean matches = passwordEncoder.matches(password, user.map(UserEntity::getPasswordHash).orElse(dummyHash));
        if (user.isEmpty() || !matches) {
            audit.recordAs(username, "-", "LOGIN_FAILED", username, "Sai tên đăng nhập hoặc mật khẩu", false);
            throw new ApiException(HttpStatus.UNAUTHORIZED, "Sai tên đăng nhập hoặc mật khẩu");
        }
        throttle.succeeded(username);
        if (!user.get().isEnabled()) {
            // chỉ người biết đúng mật khẩu mới thấy thông báo này, nên không lộ tài khoản nào tồn tại
            audit.recordAs(username, user.get().getRole().name(), "LOGIN_DISABLED", username,
                    "Tài khoản đã bị vô hiệu hóa", false);
            throw new ApiException(HttpStatus.UNAUTHORIZED, "Tài khoản đã bị vô hiệu hóa, liên hệ quản trị viên");
        }

        byte[] raw = new byte[32];
        random.nextBytes(raw);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(raw);
        Instant now = clock.instant();
        Instant expiresAt = now.plus(TOKEN_LIFETIME);
        tx.executeWithoutResult(s -> {
            tokens.deleteExpired(now);
            tokens.save(new AuthTokenEntity(Hashes.sha256Hex(token), username, now, expiresAt));
        });
        audit.recordAs(username, user.get().getRole().name(), "LOGIN", username, null, true);
        return new Session(token, user.get(), expiresAt);
    }

    public Optional<CurrentUser> authenticate(String token) {
        return tokens.findById(Hashes.sha256Hex(token))
                .filter(t -> clock.instant().isBefore(t.getExpiresAt()))
                .flatMap(t -> users.findById(t.getUsername()))
                .filter(UserEntity::isEnabled)
                .map(u -> new CurrentUser(u.getUsername(), u.getRole(), u.isMustChangePassword(), u.getRouteId(),
                        u.getPassengerId()));
    }

    /**
     * Người đang đăng nhập nhập lại mật khẩu trước thao tác nhạy cảm. Lần sai được đếm chung với đăng nhập, nên
     * token bị lộ cũng không dùng để dò mật khẩu được.
     */
    public void confirmPassword(String password) {
        String username = CurrentUser.get().username();
        if (!throttle.tryAttempt(username)) {
            audit.independently(() -> {
                audit.record("LOGIN_LOCKED", username, "Xác nhận mật khẩu khi đang bị khóa tạm", false);
                return null;
            });
            throw new ApiException(HttpStatus.TOO_MANY_REQUESTS,
                    "Nhập sai mật khẩu quá nhiều lần, vui lòng thử lại sau 5 phút");
        }
        String hash = users.findById(username).map(UserEntity::getPasswordHash).orElse(dummyHash);
        if (password == null || !passwordEncoder.matches(password, hash)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "Mật khẩu hiện tại không đúng");
        }
        throttle.succeeded(username);
    }

    /** Đổi mật khẩu của chính mình; mọi phiên khác của tài khoản bị thu hồi, phiên đang dùng được giữ. */
    public void changePassword(String token, String oldPassword, String newPassword) {
        String username = CurrentUser.get().username();
        audit.audited("PASSWORD_CHANGE", username, (String) null, () -> {
            confirmPassword(oldPassword);
            UserEntity user = users.findForUpdate(username).orElseThrow(
                    () -> new ApiException(HttpStatus.UNAUTHORIZED, "Chưa đăng nhập hoặc phiên đã hết hạn"));
            PasswordPolicy.checkPassword(username, newPassword);
            if (passwordEncoder.matches(newPassword, user.getPasswordHash())) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "Mật khẩu mới phải khác mật khẩu hiện tại");
            }
            user.setPasswordHash(passwordEncoder.encode(newPassword));
            user.setMustChangePassword(false);
            user.setUpdatedAt(clock.instant());
            tokens.deleteOthers(username, Hashes.sha256Hex(token));
            return null;
        });
    }

    /** Thu hồi mọi phiên đăng nhập (và phiên chủ thẻ mở từ chúng) của một tài khoản; bên gọi mở giao dịch. */
    public void revokeSessions(String username) {
        tokens.deleteByUsername(username);
        holderSessions.deleteByUsername(username);
    }

    public void logout(String token) {
        tx.executeWithoutResult(s -> tokens.deleteByHash(Hashes.sha256Hex(token)));
        audit.record("LOGOUT", CurrentUser.get().username(), null, true);
    }
}
