package com.buscard.backend.repo;

import com.buscard.backend.domain.BlacklistEntity;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

public interface BlacklistRepository extends JpaRepository<BlacklistEntity, String> {

    List<BlacklistEntity> findAllByOrderByCreatedAtDesc();
}
