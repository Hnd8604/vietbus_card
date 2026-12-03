package com.buscard.backend.repo;

import com.buscard.backend.domain.TopUpVoucherEntity;
import com.buscard.common.CardConstants.PassType;
import java.time.LocalDateTime;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

public interface TopUpVoucherRepository extends JpaRepository<TopUpVoucherEntity, Long> {

    /** In any status; transfers first, then oldest first. */
    @Query("""
            select v from TopUpVoucherEntity v
            where v.cardId = :cardId and v.kind = com.buscard.backend.domain.TopUpVoucherEntity.Kind.TOP_UP
              and v.amount = :amount and v.payloadTime = :payloadTime
            order by v.transfer desc, v.id""")
    List<TopUpVoucherEntity> findMatching(String cardId, long amount, LocalDateTime payloadTime);

    /** BUY_PASS vouchers in any status; transfers first, then oldest first. */
    @Query("""
            select v from TopUpVoucherEntity v
            where v.cardId = :cardId and v.kind = com.buscard.backend.domain.TopUpVoucherEntity.Kind.BUY_PASS
              and v.amount = :price and v.payloadTime = :payloadTime and v.passType = :type and v.passRoute = :route
            order by v.transfer desc, v.id""")
    List<TopUpVoucherEntity> findMatchingPass(String cardId, long price, LocalDateTime payloadTime, PassType type,
                                              int route);

    /** Top-ups the issuer signed for this card whose record has not arrived. */
    @Query("""
            select v from TopUpVoucherEntity v
            where v.cardId = :cardId and v.kind = com.buscard.backend.domain.TopUpVoucherEntity.Kind.TOP_UP
              and v.status = com.buscard.backend.domain.TopUpVoucherEntity.Status.UNUSED""")
    List<TopUpVoucherEntity> findUnmatchedTopUps(String cardId);

    /** Pass purchases the issuer signed for this card and did not void. */
    @Query("""
            select v from TopUpVoucherEntity v
            where v.cardId = :cardId and v.kind = com.buscard.backend.domain.TopUpVoucherEntity.Kind.BUY_PASS
              and v.status <> com.buscard.backend.domain.TopUpVoucherEntity.Status.VOID""")
    List<TopUpVoucherEntity> findSignedPasses(String cardId);

    @Modifying(flushAutomatically = true)
    @Query("""
            update TopUpVoucherEntity v
            set v.status = com.buscard.backend.domain.TopUpVoucherEntity.Status.VOID
            where v.cardId = :cardId and v.transfer = true and v.kind = :kind
              and v.status = com.buscard.backend.domain.TopUpVoucherEntity.Status.UNUSED""")
    void voidUnusedTransfers(String cardId, TopUpVoucherEntity.Kind kind);
}
