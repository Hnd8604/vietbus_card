package com.buscard.backend.api;

import com.buscard.backend.domain.PassengerEntity;
import com.buscard.backend.service.ApiException;
import com.buscard.backend.service.PassengerService;
import com.buscard.common.CardConstants.Category;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Past;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Base64;
import org.springframework.http.HttpStatus;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/passengers")
public class PassengerController {

    private final PassengerService passengers;

    public PassengerController(PassengerService passengers) {
        this.passengers = passengers;
    }

    public record PassengerRequest(
            @NotBlank @Size(max = 100) String fullName,
            @NotNull @Past LocalDate dateOfBirth,
            @NotBlank @Pattern(regexp = "\\+?[0-9][0-9 .-]{7,13}", message = "số điện thoại không hợp lệ") String phone,
            Category category) {
    }

    public record PassengerDto(Long id, String fullName, LocalDate dateOfBirth, String phone, Category category,
                               boolean hasPhoto, LocalDateTime createdAt, LocalDateTime updatedAt) {
        static PassengerDto from(PassengerEntity p) {
            return new PassengerDto(p.getId(), p.getFullName(), p.getDateOfBirth(), p.getPhone(), p.getCategory(),
                    p.isHasPhoto(), Times.local(p.getCreatedAt()), Times.local(p.getUpdatedAt()));
        }
    }

    public record PhotoDto(@NotBlank String photoBase64) {
    }

    @PostMapping
    public PassengerDto create(@Validated @RequestBody PassengerRequest req) {
        return PassengerDto.from(
                passengers.create(req.fullName(), req.dateOfBirth(), req.phone(), req.category()));
    }

    @PutMapping("/{id}")
    public PassengerDto update(@PathVariable long id, @Validated @RequestBody PassengerRequest req) {
        return PassengerDto.from(
                passengers.update(id, req.fullName(), req.dateOfBirth(), req.phone(), req.category()));
    }

    @GetMapping
    public Page<PassengerDto> list(@RequestParam(required = false) String q,
                                   @RequestParam(defaultValue = "0") int page,
                                   @RequestParam(defaultValue = "50") int size) {
        return Page.of(passengers.search(q, page, size), PassengerDto::from);
    }

    @GetMapping("/{id}")
    public PassengerDto get(@PathVariable long id) {
        return PassengerDto.from(passengers.get(id));
    }

    @PutMapping("/{id}/photo")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void setPhoto(@PathVariable long id, @Validated @RequestBody PhotoDto req) {
        byte[] jpeg;
        try {
            jpeg = Base64.getDecoder().decode(req.photoBase64());
        } catch (IllegalArgumentException e) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "photoBase64: base64 không hợp lệ");
        }
        passengers.setPhoto(id, jpeg);
    }

    @GetMapping("/{id}/photo")
    public PhotoDto getPhoto(@PathVariable long id) {
        return new PhotoDto(Base64.getEncoder().encodeToString(passengers.getPhoto(id)));
    }
}
