package com.buscard.backend.api;

import java.util.List;
import java.util.function.Function;

/** Paged list body: {@code {"items":[...],"total":n}}. */
public record Page<T>(List<T> items, long total) {

    static <E, T> Page<T> of(org.springframework.data.domain.Page<E> page, Function<E, T> map) {
        return new Page<>(page.getContent().stream().map(map).toList(), page.getTotalElements());
    }
}
