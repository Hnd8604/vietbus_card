package com.buscard.backend.repo;

import com.buscard.backend.domain.CardEntity;
import jakarta.persistence.LockModeType;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;

public interface CardRepository extends JpaRepository<CardEntity, String>, JpaSpecificationExecutor<CardEntity> {

    /** Loads the card and locks its row; every operation that changes a card starts with this. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select c from CardEntity c where c.cardId = :cardId")
    Optional<CardEntity> findForUpdate(String cardId);

    boolean existsByPublicKeyHash(String publicKeyHash);

    boolean existsByPassRoute(int passRoute);

    boolean existsByTransferPassRoute(Integer transferPassRoute);

    List<CardEntity> findByPublicKeyHashIsNull();

    List<CardEntity> findByPassengerId(Long passengerId);
}
