package com.buscard.backend.service;

import jakarta.persistence.criteria.Predicate;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.Locale;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.http.HttpStatus;

/** Các khối dựng truy vấn dùng chung cho các endpoint danh sách. */
final class Specs {

    private static final int MAX_PAGE_SIZE = 500;

    private Specs() {
    }

    /** Khớp chuỗi con không phân biệt hoa thường trên bất kỳ trường nào. */
    static <T> Specification<T> contains(String q, String... fields) {
        String pattern = "%" + q.trim().toLowerCase(Locale.ROOT)
                .replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%";
        return (root, cq, cb) -> cb.or(Arrays.stream(fields)
                .map(f -> cb.like(cb.lower(root.get(f)), pattern, '\\'))
                .toArray(Predicate[]::new));
    }

    /** Cả hai ngày đều bao gồm; null nghĩa là không giới hạn. */
    static <T> Specification<T> between(String field, LocalDate from, LocalDate to) {
        checkRange(from, to);
        return (root, cq, cb) -> {
            Predicate p = cb.conjunction();
            if (from != null) {
                p = cb.and(p, cb.greaterThanOrEqualTo(root.get(field), from.atStartOfDay()));
            }
            if (to != null) {
                p = cb.and(p, cb.lessThan(root.get(field), to.plusDays(1).atStartOfDay()));
            }
            return p;
        };
    }

    static <T> Specification<T> equal(String field, Object value) {
        return (root, cq, cb) -> value == null ? cb.conjunction() : cb.equal(root.get(field), value);
    }

    static void checkRange(LocalDate from, LocalDate to) {
        if (from != null && to != null && from.isAfter(to)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "Khoảng ngày không hợp lệ: from sau to");
        }
    }

    static Pageable page(int page, int size, Sort sort) {
        if (page < 0 || size < 1) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "page phải >= 0 và size phải >= 1");
        }
        int clamped = Math.min(size, MAX_PAGE_SIZE);
        // cơ sở dữ liệu nhận offset dòng dạng int
        if ((long) page * clamped > Integer.MAX_VALUE) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "page quá lớn");
        }
        return PageRequest.of(page, clamped, sort);
    }
}
