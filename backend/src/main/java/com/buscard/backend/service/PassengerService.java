package com.buscard.backend.service;

import com.buscard.backend.domain.PassengerEntity;
import com.buscard.backend.domain.PassengerPhotoEntity;
import com.buscard.backend.domain.Role;
import com.buscard.backend.repo.PassengerPhotoRepository;
import com.buscard.backend.repo.PassengerRepository;
import com.buscard.backend.security.CurrentUser;
import com.buscard.common.CardConstants.Category;
import com.buscard.common.PassengerProfile;
import java.time.Clock;
import java.time.LocalDate;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Passenger registry. */
@Service
public class PassengerService {

    public static final int PHOTO_MAX_BYTES = 8 * 1024;

    private final PassengerRepository passengers;
    private final PassengerPhotoRepository photos;
    private final AuditService audit;
    private final CardService cards;
    private final Clock clock;

    public PassengerService(PassengerRepository passengers, PassengerPhotoRepository photos, AuditService audit,
                            CardService cards, Clock clock) {
        this.passengers = passengers;
        this.photos = photos;
        this.audit = audit;
        this.cards = cards;
        this.clock = clock;
    }

    public PassengerEntity create(String fullName, LocalDate dateOfBirth, String phone, Category category) {
        if (category == null) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "category: không được để trống");
        }
        checkFitsOnCard(fullName, dateOfBirth, phone, category);
        return audit.audited("PASSENGER_CREATE", null, p -> "id=" + p.getId() + ", đối tượng " + p.getCategory(),
                () -> passengers.save(
                        new PassengerEntity(fullName.trim(), dateOfBirth, phone.trim(), category, clock.instant())));
    }

    /** A null {@code category} leaves it unchanged; only ADMIN may change it. */
    public PassengerEntity update(long id, String fullName, LocalDate dateOfBirth, String phone, Category category) {
        return audit.audited("PASSENGER_UPDATE", String.valueOf(id), p -> "đối tượng " + p.getCategory(), () -> {
            PassengerEntity p = get(id);
            Category wanted = category == null ? p.getCategory() : category;
            if (wanted != p.getCategory() && !CurrentUser.get().is(Role.ADMIN)) {
                throw new ApiException(HttpStatus.FORBIDDEN, "Chỉ quản trị viên được đổi đối tượng ưu tiên");
            }
            checkFitsOnCard(fullName, dateOfBirth, phone, wanted);
            p.setFullName(fullName.trim());
            p.setDateOfBirth(dateOfBirth);
            p.setPhone(phone.trim());
            boolean changed = wanted != p.getCategory();
            p.setCategory(wanted);
            p.setUpdatedAt(clock.instant());
            PassengerEntity saved = passengers.save(p);
            if (changed) {
                cards.followPassengerCategory(id, wanted);
            }
            return saved;
        });
    }

    @Transactional(readOnly = true)
    public PassengerEntity get(long id) {
        return passengers.findById(id).orElseThrow(
                () -> new ApiException(HttpStatus.NOT_FOUND, "Không tìm thấy hành khách: " + id));
    }

    @Transactional(readOnly = true)
    public Page<PassengerEntity> search(String q, int page, int size) {
        Specification<PassengerEntity> spec = q == null || q.isBlank()
                ? Specification.where(null) : Specs.contains(q, "fullName", "phone");
        return passengers.findAll(spec, Specs.page(page, size, Sort.by(Sort.Direction.DESC, "id")));
    }

    public void setPhoto(long id, byte[] jpeg) {
        if (jpeg.length > PHOTO_MAX_BYTES) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "Ảnh vượt quá 8 KB");
        }
        if (jpeg.length < 4 || (jpeg[0] & 0xFF) != 0xFF || (jpeg[1] & 0xFF) != 0xD8 || (jpeg[2] & 0xFF) != 0xFF) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "Ảnh phải là JPEG");
        }
        audit.audited("PASSENGER_PHOTO", String.valueOf(id), jpeg.length + " byte", () -> {
            PassengerEntity p = get(id);
            photos.save(new PassengerPhotoEntity(id, jpeg));
            p.setHasPhoto(true);
            p.setUpdatedAt(clock.instant());
            return passengers.save(p);
        });
    }

    @Transactional(readOnly = true)
    public byte[] getPhoto(long id) {
        get(id);
        return photos.findById(id).map(PassengerPhotoEntity::getJpeg).orElseThrow(
                () -> new ApiException(HttpStatus.NOT_FOUND, "Hành khách chưa có ảnh"));
    }

    /** The profile must fit the card's 192-byte encrypted record. */
    private static void checkFitsOnCard(String name, LocalDate dob, String phone, Category category) {
        try {
            new PassengerProfile(name.trim(), dob, phone.trim(), category).encode();
        } catch (IllegalArgumentException e) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "fullName: quá dài để ghi lên thẻ");
        }
    }
}
