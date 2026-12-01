package com.buscard.backend.repo;

import com.buscard.backend.domain.PassengerPhotoEntity;
import org.springframework.data.jpa.repository.JpaRepository;

public interface PassengerPhotoRepository extends JpaRepository<PassengerPhotoEntity, Long> {
}
