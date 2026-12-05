package com.buscard.backend.api;

import com.buscard.backend.domain.Role;
import com.buscard.backend.domain.UserEntity;
import com.buscard.backend.service.UserService;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.LocalDateTime;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Quản lý tài khoản (chỉ ADMIN, theo quy tắc mặc định của SecurityConfig). Không bao giờ trả về mật khẩu hay hash. */
@RestController
@RequestMapping("/api/users")
public class UserController {

    private final UserService userService;

    public UserController(UserService userService) {
        this.userService = userService;
    }

    public record CreateUserRequest(@NotBlank @Size(max = 64) String username, @NotBlank @Size(max = 100) String fullName,
                                    @NotNull Role role, @NotNull @Size(max = 200) String password, Integer routeId) {

        @Override
        public String toString() {
            return "CreateUserRequest[" + username + ", " + role + "]";
        }
    }

    public record UpdateUserRequest(@NotBlank @Size(max = 100) String fullName, @NotNull Role role,
                                    @NotNull Boolean enabled, Integer routeId) {
    }

    public record ResetPasswordRequest(@NotNull @Size(max = 200) String password) {

        @Override
        public String toString() {
            return "ResetPasswordRequest[***]";
        }
    }

    public record UserDto(String username, String fullName, Role role, boolean enabled, boolean mustChangePassword,
                          Integer routeId, Long passengerId, LocalDateTime createdAt, LocalDateTime updatedAt) {
        static UserDto from(UserEntity u) {
            return new UserDto(u.getUsername(), u.getFullName(), u.getRole(), u.isEnabled(), u.isMustChangePassword(),
                    u.getRouteId(), u.getPassengerId(), Times.local(u.getCreatedAt()), Times.local(u.getUpdatedAt()));
        }
    }

    @GetMapping
    public Page<UserDto> list(@RequestParam(required = false) String q,
                              @RequestParam(required = false) Role role,
                              @RequestParam(required = false) Boolean enabled,
                              @RequestParam(defaultValue = "0") int page,
                              @RequestParam(defaultValue = "50") int size) {
        return Page.of(userService.search(q, role, enabled, page, size), UserDto::from);
    }

    @GetMapping("/{username}")
    public UserDto get(@PathVariable String username) {
        return UserDto.from(userService.get(username));
    }

    @PostMapping
    public UserDto create(@Validated @RequestBody CreateUserRequest req) {
        return UserDto.from(userService.createStaff(req.username(), req.fullName(), req.role(), req.password(),
                req.routeId()));
    }

    @PutMapping("/{username}")
    public UserDto update(@PathVariable String username, @Validated @RequestBody UpdateUserRequest req) {
        return UserDto.from(userService.update(username, req.fullName(), req.role(), req.enabled(), req.routeId()));
    }

    @PostMapping("/{username}/reset-password")
    public UserDto resetPassword(@PathVariable String username, @Validated @RequestBody ResetPasswordRequest req) {
        return UserDto.from(userService.resetPassword(username, req.password()));
    }
}
