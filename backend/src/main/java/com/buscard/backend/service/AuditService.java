package com.buscard.backend.service;

import com.buscard.backend.domain.AuditLogEntity;
import com.buscard.backend.repo.AuditLogRepository;
import com.buscard.backend.security.CurrentUser;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.function.Function;
import java.util.function.Supplier;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Nhật ký hệ thống. Thao tác thành công được ghi nguyên tử cùng thay đổi nó mô tả; lần từ chối được ghi trong
 * một giao dịch riêng để không mất khi rollback. Không bao giờ đưa bí mật hay PIN vào {@code detail}.
 */
@Service
public class AuditService {

    private final AuditLogRepository logs;
    private final TransactionTemplate tx;
    private final TransactionTemplate newTx;
    private final Clock clock;

    public AuditService(AuditLogRepository logs, PlatformTransactionManager txManager, Clock clock) {
        this.logs = logs;
        this.tx = new TransactionTemplate(txManager);
        this.newTx = new TransactionTemplate(txManager);
        this.newTx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.clock = clock;
    }

    /** Chạy {@code work} trong một giao dịch và ghi nhật ký kết quả. */
    public <T> T audited(String action, String target, Function<T, String> detail, Supplier<T> work) {
        try {
            return tx.execute(s -> {
                T result = work.get();
                record(action, target, detail.apply(result), true);
                return result;
            });
        } catch (RuntimeException e) {
            String reason = e instanceof ApiException ? e.getMessage() : e.getClass().getSimpleName();
            newTx.executeWithoutResult(s -> record(action, target, reason, false));
            throw e;
        }
    }

    /** Commit {@code work} riêng, kể cả khi giao dịch của bên gọi sau đó bị rollback. */
    public <T> T independently(Supplier<T> work) {
        return newTx.execute(s -> work.get());
    }

    /** Chạy {@code work} trong một giao dịch mà không ghi nhật ký. */
    public <T> T transactional(Supplier<T> work) {
        return tx.execute(s -> work.get());
    }

    public <T> T audited(String action, String target, String detail, Supplier<T> work) {
        return audited(action, target, r -> detail, work);
    }

    /** Ghi nhật ký một sự kiện trong giao dịch hiện tại, nếu có. */
    public void record(String action, String target, String detail, boolean success) {
        CurrentUser user = CurrentUser.get();
        recordAs(user.username(), user.roleName(), action, target, detail, success);
    }

    public void recordAs(String username, String role, String action, String target, String detail, boolean success) {
        logs.save(new AuditLogEntity(LocalDateTime.now(clock).truncatedTo(ChronoUnit.SECONDS), cut(username, 64), role,
                action, cut(target, 128), cut(detail, 4000), success));
    }

    public Page<AuditLogEntity> search(String q, String action, LocalDate from, LocalDate to, int page, int size) {
        Specification<AuditLogEntity> spec = Specs.between("time", from, to);
        if (action != null && !action.isBlank()) {
            spec = spec.and((r, cq, cb) -> cb.equal(r.get("action"), action.trim()));
        }
        if (q != null && !q.isBlank()) {
            spec = spec.and(Specs.contains(q, "username", "target", "detail", "action"));
        }
        return logs.findAll(spec, Specs.page(page, size, Sort.by(Sort.Direction.DESC, "id")));
    }

    private static String cut(String s, int max) {
        return s == null || s.length() <= max ? s : s.substring(0, max);
    }
}
