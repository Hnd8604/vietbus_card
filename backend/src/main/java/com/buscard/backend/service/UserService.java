package com.buscard.backend.service;

import com.buscard.backend.domain.AdminStatus;
import com.buscard.backend.domain.CardEntity;
import com.buscard.backend.domain.PassengerEntity;
import com.buscard.backend.domain.Role;
import com.buscard.backend.domain.UserEntity;
import com.buscard.backend.repo.BusRouteRepository;
import com.buscard.backend.repo.CardRepository;
import com.buscard.backend.repo.PassengerRepository;
import com.buscard.backend.repo.UserRepository;
import com.buscard.backend.security.AuthService;
import com.buscard.backend.security.CurrentUser;
import com.buscard.backend.security.PasswordPolicy;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Quản lý tài khoản. Nhân viên do Admin tạo, sửa, khóa và đặt lại mật khẩu. Tài khoản hành khách chỉ được tạo và
 * đặt lại mật khẩu tại quầy khi chủ thẻ đã nhập PIN trên thẻ (phiên chủ thẻ), không ai đặt hộ được mật khẩu đó.
 */
@Service
public class UserService {

    private final UserRepository users;
    private final BusRouteRepository routes;
    private final CardRepository cards;
    private final PassengerRepository passengers;
    private final CardAuthService cardAuth;
    private final AuthService authService;
    private final PasswordEncoder passwordEncoder;
    private final AuditService audit;
    private final Clock clock;

    public UserService(UserRepository users, BusRouteRepository routes, CardRepository cards,
                       PassengerRepository passengers, CardAuthService cardAuth, AuthService authService,
                       PasswordEncoder passwordEncoder, AuditService audit, Clock clock) {
        this.users = users;
        this.routes = routes;
        this.cards = cards;
        this.passengers = passengers;
        this.cardAuth = cardAuth;
        this.authService = authService;
        this.passwordEncoder = passwordEncoder;
        this.audit = audit;
        this.clock = clock;
    }

    // ------------------------------------------------------------------ truy vấn

    @Transactional(readOnly = true)
    public Page<UserEntity> search(String q, Role role, Boolean enabled, int page, int size) {
        Specification<UserEntity> spec = Specs.<UserEntity>equal("role", role).and(Specs.equal("enabled", enabled));
        if (q != null && !q.isBlank()) {
            spec = spec.and(Specs.contains(q, "username", "fullName"));
        }
        return users.findAll(spec, Specs.page(page, size, Sort.by("username")));
    }

    @Transactional(readOnly = true)
    public UserEntity get(String username) {
        return users.findById(PasswordPolicy.normalizeUsername(username)).orElseThrow(() -> notFound(username));
    }

    // ------------------------------------------------------------------ nhân viên (ADMIN)

    /** Tài khoản mới phải đổi mật khẩu ở lần đăng nhập đầu, vì Admin đã biết mật khẩu ban đầu. */
    public UserEntity createStaff(String rawUsername, String fullName, Role role, String password, Integer routeId) {
        String username = PasswordPolicy.normalizeUsername(rawUsername);
        return audit.audited("USER_CREATE", username, u -> describe(u), () -> {
            PasswordPolicy.checkUsername(username);
            requireStaffRole(role);
            checkRoute(role, routeId);
            PasswordPolicy.checkPassword(username, password);
            if (users.existsById(username)) {
                throw new ApiException(HttpStatus.CONFLICT, "Tên đăng nhập đã được dùng: " + username);
            }
            UserEntity user = new UserEntity(username, passwordEncoder.encode(password), role, clock.instant());
            user.setFullName(cleanName(fullName));
            user.setRouteId(routeId);
            user.setMustChangePassword(true);
            return users.save(user);
        });
    }

    /**
     * Sửa họ tên, vai trò, trạng thái và tuyến. Đổi vai trò, tuyến hoặc vô hiệu hóa thì mọi phiên đang mở của tài
     * khoản bị thu hồi. Không ai tự hạ quyền hay tự khóa mình, và luôn còn ít nhất một Admin hoạt động.
     */
    public UserEntity update(String rawUsername, String fullName, Role role, boolean enabled, Integer routeId) {
        String username = PasswordPolicy.normalizeUsername(rawUsername);
        List<String> changes = new ArrayList<>();
        return audit.audited("USER_UPDATE", username, u -> String.join("; ", changes), () -> {
            if (role == null) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "role: không được để trống");
            }
            // khóa mọi Admin đang hoạt động trước, theo cùng một thứ tự, để hai lệnh song song không cùng gỡ Admin cuối
            List<UserEntity> admins = users.lockEnabledByRole(Role.ADMIN);
            UserEntity user = users.findForUpdate(username).orElseThrow(() -> notFound(username));
            if (user.getRole() == Role.PASSENGER || role == Role.PASSENGER) {
                if (user.getRole() != role) {
                    throw new ApiException(HttpStatus.BAD_REQUEST,
                            "Không thể chuyển giữa tài khoản hành khách và tài khoản nhân viên");
                }
            }
            checkRoute(role, routeId);
            boolean self = username.equals(CurrentUser.get().username());
            if (self && (role != user.getRole() || !enabled)) {
                throw new ApiException(HttpStatus.CONFLICT, "Không thể tự đổi vai trò hoặc tự khóa tài khoản của mình");
            }
            boolean losesAdmin = user.getRole() == Role.ADMIN && user.isEnabled() && (role != Role.ADMIN || !enabled);
            if (losesAdmin && admins.size() <= 1) {
                throw new ApiException(HttpStatus.CONFLICT, "Phải còn ít nhất một tài khoản Admin đang hoạt động");
            }

            String name = cleanName(fullName);
            if (!Objects.equals(name, user.getFullName())) {
                changes.add("họ tên: " + user.getFullName() + " -> " + name);
            }
            boolean revoke = false;
            if (role != user.getRole()) {
                changes.add("vai trò: " + user.getRole() + " -> " + role);
                revoke = true;
            }
            if (enabled != user.isEnabled()) {
                changes.add(enabled ? "mở khóa" : "vô hiệu hóa");
                revoke |= !enabled;
            }
            if (!Objects.equals(routeId, user.getRouteId())) {
                changes.add("tuyến: " + routeLabel(user.getRouteId()) + " -> " + routeLabel(routeId));
                revoke = true;
            }
            user.setFullName(name);
            user.setRole(role);
            user.setEnabled(enabled);
            user.setRouteId(routeId);
            user.setUpdatedAt(clock.instant());
            if (revoke) {
                authService.revokeSessions(username);
                changes.add("thu hồi phiên đăng nhập");
            }
            return user;
        });
    }

    /**
     * Admin đặt mật khẩu tạm cho nhân viên; tài khoản phải đổi lại khi đăng nhập. Mật khẩu hành khách chỉ đặt lại
     * được tại quầy bằng thẻ và PIN.
     */
    public UserEntity resetPassword(String rawUsername, String password) {
        String username = PasswordPolicy.normalizeUsername(rawUsername);
        return audit.audited("PASSWORD_RESET", username, (String) null, () -> {
            UserEntity user = users.findForUpdate(username).orElseThrow(() -> notFound(username));
            if (user.getRole() == Role.PASSENGER) {
                throw new ApiException(HttpStatus.BAD_REQUEST,
                        "Mật khẩu hành khách được đặt lại tại quầy bằng thẻ và PIN của chủ thẻ");
            }
            if (username.equals(CurrentUser.get().username())) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "Dùng chức năng đổi mật khẩu cho tài khoản của mình");
            }
            PasswordPolicy.checkPassword(username, password);
            user.setPasswordHash(passwordEncoder.encode(password));
            user.setMustChangePassword(true);
            user.setUpdatedAt(clock.instant());
            authService.revokeSessions(username);
            return user;
        });
    }

    // ------------------------------------------------------------------ hành khách (tại quầy, có phiên chủ thẻ)

    @Transactional(readOnly = true)
    public Optional<UserEntity> passengerAccount(String cardId) {
        CardEntity card = holderCard(cardId);
        return card.getPassengerId() == null ? Optional.empty() : users.findByPassengerId(card.getPassengerId());
    }

    /** Mỗi hành khách có tối đa một tài khoản; mật khẩu do chính hành khách nhập tại quầy. */
    public UserEntity createPassengerAccount(String cardId, String rawUsername, String password) {
        String username = PasswordPolicy.normalizeUsername(rawUsername);
        return audit.audited("PORTAL_ACCOUNT_CREATE", cardId, u -> "tài khoản " + username, () -> {
            CardEntity card = holderCard(cardId);
            PassengerEntity passenger = ownerOf(card);
            users.findByPassengerId(passenger.getId()).ifPresent(u -> {
                throw new ApiException(HttpStatus.CONFLICT, "Hành khách đã có tài khoản: " + u.getUsername());
            });
            PasswordPolicy.checkUsername(username);
            PasswordPolicy.checkPassword(username, password);
            if (users.existsById(username)) {
                throw new ApiException(HttpStatus.CONFLICT, "Tên đăng nhập đã được dùng: " + username);
            }
            UserEntity user = new UserEntity(username, passwordEncoder.encode(password), Role.PASSENGER,
                    clock.instant());
            user.setPassengerId(passenger.getId());
            user.setFullName(cleanName(passenger.getFullName()));
            return users.saveAndFlush(user);
        });
    }

    /** Hành khách quên mật khẩu: chứng minh bằng thẻ và PIN tại quầy rồi tự nhập mật khẩu mới. */
    public UserEntity resetPassengerPassword(String cardId, String password) {
        return audit.audited("PORTAL_PASSWORD_RESET", cardId, u -> "tài khoản " + u.getUsername(), () -> {
            CardEntity card = holderCard(cardId);
            PassengerEntity passenger = ownerOf(card);
            UserEntity user = users.findByPassengerId(passenger.getId()).flatMap(u -> users.findForUpdate(u.getUsername()))
                    .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "Hành khách chưa có tài khoản"));
            PasswordPolicy.checkPassword(user.getUsername(), password);
            user.setPasswordHash(passwordEncoder.encode(password));
            user.setMustChangePassword(false);
            user.setUpdatedAt(clock.instant());
            authService.revokeSessions(user.getUsername());
            return user;
        });
    }

    /** Thẻ có phiên chủ thẻ trong yêu cầu này (bắt buộc với mọi vai trò) và còn thuộc về chủ thẻ. */
    private CardEntity holderCard(String cardId) {
        if (!cardAuth.hasSessionFor(cardId)) {
            throw new ApiException(HttpStatus.FORBIDDEN, "Cần phiên chủ thẻ (nhập PIN trên thẻ) cho thẻ " + cardId);
        }
        CardEntity card = cards.findById(cardId).orElseThrow(
                () -> new ApiException(HttpStatus.NOT_FOUND, "Không tìm thấy thẻ: " + cardId));
        AdminStatus status = card.getAdminStatus();
        if (status == AdminStatus.LOST || status == AdminStatus.REVOKED || status == AdminStatus.REPLACED) {
            throw new ApiException(HttpStatus.CONFLICT, "Thẻ đã báo mất, bị thu hồi hoặc đã được thay thế");
        }
        return card;
    }

    private PassengerEntity ownerOf(CardEntity card) {
        if (card.getPassengerId() == null) {
            throw new ApiException(HttpStatus.CONFLICT, "Thẻ chưa gắn với hành khách nào");
        }
        return passengers.findById(card.getPassengerId()).orElseThrow(
                () -> new ApiException(HttpStatus.CONFLICT, "Thẻ chưa gắn với hành khách nào"));
    }

    // ------------------------------------------------------------------ kiểm tra

    private static void requireStaffRole(Role role) {
        if (role == null) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "role: không được để trống");
        }
        if (!role.isStaff()) {
            throw new ApiException(HttpStatus.BAD_REQUEST,
                    "Tài khoản hành khách được tạo tại quầy bằng thẻ và PIN của chủ thẻ");
        }
    }

    private void checkRoute(Role role, Integer routeId) {
        if (routeId == null) {
            return;
        }
        if (role != Role.TERMINAL) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "Chỉ tài khoản máy quẹt (TERMINAL) được gán tuyến");
        }
        if (!routes.existsById(routeId)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "Không có tuyến " + routeId);
        }
    }

    private static String cleanName(String fullName) {
        if (fullName == null || fullName.isBlank()) {
            return null;
        }
        String name = fullName.trim();
        if (name.length() > 100) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "fullName: tối đa 100 ký tự");
        }
        return name;
    }

    private static String routeLabel(Integer routeId) {
        return routeId == null ? "mọi tuyến" : String.valueOf(routeId);
    }

    private static String describe(UserEntity u) {
        return u.getRole() + (u.getFullName() == null ? "" : ", " + u.getFullName())
                + (u.getRouteId() == null ? "" : ", tuyến " + u.getRouteId());
    }

    private static ApiException notFound(String username) {
        return new ApiException(HttpStatus.NOT_FOUND, "Không tìm thấy tài khoản: " + username);
    }
}
