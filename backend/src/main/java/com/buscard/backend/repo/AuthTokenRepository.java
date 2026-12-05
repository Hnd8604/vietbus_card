package com.buscard.backend.repo;

import com.buscard.backend.domain.AuthTokenEntity;
import java.time.Instant;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

public interface AuthTokenRepository extends JpaRepository<AuthTokenEntity, String> {

    @Modifying
    @Query("delete from AuthTokenEntity t where t.expiresAt < :now")
    void deleteExpired(Instant now);

    @Modifying
    @Query("delete from AuthTokenEntity t where t.tokenHash = :hash")
    void deleteByHash(String hash);

    @Modifying
    @Query("delete from AuthTokenEntity t where t.username = :username")
    void deleteByUsername(String username);

    /** Thu hồi mọi phiên của tài khoản trừ phiên đang dùng. */
    @Modifying
    @Query("delete from AuthTokenEntity t where t.username = :username and t.tokenHash <> :keepHash")
    void deleteOthers(String username, String keepHash);
}
