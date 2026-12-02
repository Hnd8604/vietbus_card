package com.buscard.backend.repo;

import com.buscard.backend.domain.TopUpVoucherEntity;
import java.time.LocalDateTime;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

public interface TopUpVoucherRepository extends JpaRepository<TopUpVoucherEntity, Long> {

    /** In any status; transfers first, then oldest first. */
    @Query("""
            select v from TopUpVoucherEntity v
            where v.cardId = :cardId and v.amount = :amount and v.payloadTime = :payloadTime
            order by v.transfer desc, v.id""")
    List<TopUpVoucherEntity> findMatching(String cardId, long amount, LocalDateTime payloadTime);

    @Modifying(flushAutomatically = true)
    @Query("""
            update TopUpVoucherEntity v
            set v.status = com.buscard.backend.domain.TopUpVoucherEntity.Status.VOID
            where v.cardId = :cardId and v.transfer = true
              and v.status = com.buscard.backend.domain.TopUpVoucherEntity.Status.UNUSED""")
    void voidUnusedTransfers(String cardId);
}
