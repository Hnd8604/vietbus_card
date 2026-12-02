package com.buscard.backend.repo;

import com.buscard.backend.domain.CategoryHistoryEntity;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

public interface CategoryHistoryRepository extends JpaRepository<CategoryHistoryEntity, Long> {

    List<CategoryHistoryEntity> findByCardIdOrderBySinceAscIdAsc(String cardId);
}
