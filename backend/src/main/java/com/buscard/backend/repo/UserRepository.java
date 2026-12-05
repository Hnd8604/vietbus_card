package com.buscard.backend.repo;

import com.buscard.backend.domain.Role;
import com.buscard.backend.domain.UserEntity;
import jakarta.persistence.LockModeType;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;

public interface UserRepository extends JpaRepository<UserEntity, String>, JpaSpecificationExecutor<UserEntity> {

    /** Khóa dòng để hai thao tác quản trị đồng thời không cùng vượt qua kiểm tra "còn ít nhất một Admin". */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select u from UserEntity u where u.username = :username")
    Optional<UserEntity> findForUpdate(String username);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select u from UserEntity u where u.role = :role and u.enabled = true")
    List<UserEntity> lockEnabledByRole(Role role);

    boolean existsByRouteId(Integer routeId);

    Optional<UserEntity> findByPassengerId(Long passengerId);
}
