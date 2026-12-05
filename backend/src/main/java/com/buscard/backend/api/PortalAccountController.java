package com.buscard.backend.api;

import com.buscard.backend.domain.UserEntity;
import com.buscard.backend.service.ApiException;
import com.buscard.backend.service.UserService;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.LocalDateTime;
import org.springframework.http.HttpStatus;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Tài khoản hành khách của chủ thẻ, mở tại quầy (ADMIN, KIOSK) và luôn cần phiên chủ thẻ của chính thẻ đó. */
@RestController
@RequestMapping("/api/cards/{cardId}/portal-account")
public class PortalAccountController {

    private final UserService userService;

    public PortalAccountController(UserService userService) {
        this.userService = userService;
    }

    public record CreatePortalAccountRequest(@NotBlank @Size(max = 64) String username,
                                             @NotNull @Size(max = 200) String password) {

        @Override
        public String toString() {
            return "CreatePortalAccountRequest[" + username + "]";
        }
    }

    public record PortalPasswordRequest(@NotNull @Size(max = 200) String password) {

        @Override
        public String toString() {
            return "PortalPasswordRequest[***]";
        }
    }

    public record PortalAccountDto(String username, boolean enabled, LocalDateTime createdAt) {
        static PortalAccountDto from(UserEntity u) {
            return new PortalAccountDto(u.getUsername(), u.isEnabled(), Times.local(u.getCreatedAt()));
        }
    }

    @GetMapping
    public PortalAccountDto get(@PathVariable String cardId) {
        return userService.passengerAccount(cardId).map(PortalAccountDto::from)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "Hành khách chưa có tài khoản"));
    }

    @PostMapping
    public PortalAccountDto create(@PathVariable String cardId,
                                   @Validated @RequestBody CreatePortalAccountRequest req) {
        return PortalAccountDto.from(userService.createPassengerAccount(cardId, req.username(), req.password()));
    }

    @PostMapping("/reset-password")
    public PortalAccountDto resetPassword(@PathVariable String cardId,
                                          @Validated @RequestBody PortalPasswordRequest req) {
        return PortalAccountDto.from(userService.resetPassengerPassword(cardId, req.password()));
    }
}
