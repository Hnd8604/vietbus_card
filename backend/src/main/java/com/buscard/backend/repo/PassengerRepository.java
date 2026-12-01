package com.buscard.backend.repo;

import com.buscard.backend.domain.PassengerEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;

public interface PassengerRepository extends JpaRepository<PassengerEntity, Long>,
        JpaSpecificationExecutor<PassengerEntity> {
}
