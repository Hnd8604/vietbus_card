package com.buscard.backend.api;

import com.buscard.backend.domain.Role;
import com.buscard.backend.security.AuthService;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.time.LocalDateTime;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.validation.annotation.Validated;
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

    public AuthController(AuthService authService) {
        this.authService = authService;
    }

    public record LoginRequest(@NotBlank @Size(max = 64) String username, @NotBlank @Size(max = 200) String password) {

        @Override
        public String toString() {
            return "LoginRequest[" + username + "]"; // không để mật khẩu lọt vào bất kỳ log debug nào
        }
    }

    public record LoginResponse(String token, String username, Role role, LocalDateTime expiresAt) {
    }

    @PostMapping("/login")
    public LoginResponse login(@Validated @RequestBody LoginRequest req) {
        AuthService.Session s = authService.login(req.username(), req.password());
        return new LoginResponse(s.token(), s.user().getUsername(), s.user().getRole(), Times.local(s.expiresAt()));
    }

    @PostMapping("/logout")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void logout(@RequestHeader(HttpHeaders.AUTHORIZATION) String authorization) {
        authService.logout(authorization.substring("Bearer ".length()).trim());
    }
}
