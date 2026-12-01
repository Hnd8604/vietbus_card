package com.buscard.backend.api;

import com.buscard.backend.domain.BlacklistEntity;
import com.buscard.backend.domain.BlacklistSource;
import com.buscard.backend.service.BlacklistService;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.time.LocalDateTime;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/blacklist")
public class BlacklistController {

    private final BlacklistService blacklist;

    public BlacklistController(BlacklistService blacklist) {
        this.blacklist = blacklist;
    }

    public record AddRequest(@NotBlank String cardId, @NotBlank @Size(max = 200) String reason) {
    }

    public record EntryDto(String cardId, String reason, BlacklistSource source, String createdBy,
                           LocalDateTime createdAt) {
        static EntryDto from(BlacklistEntity e) {
            return new EntryDto(e.getCardId(), e.getReason(), e.getSource(), e.getCreatedBy(),
                    Times.local(e.getCreatedAt()));
        }
    }

    @GetMapping
    public List<EntryDto> list() {
        return blacklist.list().stream().map(EntryDto::from).toList();
    }

    @PostMapping
    public EntryDto add(@Validated @RequestBody AddRequest req) {
        return EntryDto.from(blacklist.addManually(req.cardId(), req.reason()));
    }

    @DeleteMapping("/{cardId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void remove(@PathVariable String cardId) {
        blacklist.remove(cardId);
    }
}
