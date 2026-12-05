package com.buscard.backend.repo;

import com.buscard.backend.domain.HolderSessionEntity;
import java.time.Instant;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

public interface HolderSessionRepository extends JpaRepository<HolderSessionEntity, String> {

    @Modifying
    @Query("delete from HolderSessionEntity s where s.expiresAt < :now")
    void deleteExpired(Instant now);

    @Modifying
    @Query("delete from HolderSessionEntity s where s.username = :username")
    void deleteByUsername(String username);
}
