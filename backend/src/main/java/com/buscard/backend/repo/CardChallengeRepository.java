package com.buscard.backend.repo;

import com.buscard.backend.domain.CardChallengeEntity;
import java.time.Instant;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

public interface CardChallengeRepository extends JpaRepository<CardChallengeEntity, String> {

    @Modifying
    @Query("delete from CardChallengeEntity c where c.expiresAt < :now")
    void deleteExpired(Instant now);

    /** Deletes the challenge if it belongs to the card and is still valid; returns 1 if it did. */
    @Modifying
    @Query("delete from CardChallengeEntity c where c.challengeHex = :hex and c.cardId = :cardId and c.expiresAt >= :now")
    int consume(String hex, String cardId, Instant now);
}
