package com.buscard.backend.api;

import com.buscard.backend.domain.Role;
import com.buscard.backend.domain.UserEntity;
import com.buscard.backend.security.AuthService;
import com.buscard.backend.security.CurrentUser;
import com.buscard.backend.service.UserService;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.LocalDateTime;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/auth")
public class AuthController {

    private final AuthService authService;
    private final UserService userService;

    public AuthController(AuthService authService, UserService userService) {
        this.authService = authService;
        this.userService = userService;
    }

    public record LoginRequest(@NotBlank @Size(max = 64) String username, @NotBlank @Size(max = 200) String password) {

        @Override
        public String toString() {
            return "LoginRequest[" + username + "]"; // không để mật khẩu lọt vào bất kỳ log debug nào
        }
    }

    public record LoginResponse(String token, String username, Role role, LocalDateTime expiresAt, String fullName,
                                boolean mustChangePassword, Integer routeId, Long passengerId) {
    }

    public record MeResponse(String username, Role role, String fullName, boolean mustChangePassword,
                             Integer routeId, Long passengerId) {
    }

    public record ChangePasswordRequest(@NotNull @Size(max = 200) String oldPassword,
                                        @NotNull @Size(max = 200) String newPassword) {

        @Override
        public String toString() {
            return "ChangePasswordRequest[***]";
        }
    }

    @PostMapping("/login")
    public LoginResponse login(@Validated @RequestBody LoginRequest req) {
        AuthService.Session s = authService.login(req.username(), req.password());
        UserEntity u = s.user();
        return new LoginResponse(s.token(), u.getUsername(), u.getRole(), Times.local(s.expiresAt()), u.getFullName(),
                u.isMustChangePassword(), u.getRouteId(), u.getPassengerId());
    }

    @GetMapping("/me")
    public MeResponse me() {
        UserEntity u = userService.get(CurrentUser.get().username());
        return new MeResponse(u.getUsername(), u.getRole(), u.getFullName(), u.isMustChangePassword(), u.getRouteId(),
                u.getPassengerId());
    }

    @PostMapping("/change-password")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void changePassword(@RequestHeader(HttpHeaders.AUTHORIZATION) String authorization,
                               @Validated @RequestBody ChangePasswordRequest req) {
        authService.changePassword(bearer(authorization), req.oldPassword(), req.newPassword());
    }

    @PostMapping("/logout")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void logout(@RequestHeader(HttpHeaders.AUTHORIZATION) String authorization) {
        authService.logout(bearer(authorization));
    }

    private static String bearer(String authorization) {
        return authorization.substring("Bearer ".length()).trim();
    }
}
