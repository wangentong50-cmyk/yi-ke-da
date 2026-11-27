package com.example.ykdsummer.fashion.application;

import com.example.ykdsummer.fashion.persistence.FashionWardrobeOperationRepository;
import com.example.ykdsummer.fashion.persistence.FashionWardrobeConfirmationAttemptStore;
import java.util.ArrayList;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

/** Reads committed receipts after the write transaction has ended; never retries a write. */
@Service
@ConditionalOnProperty(prefix = "app.persistence", name = "enabled", havingValue = "true")
public class WardrobeConfirmationRecovery {
    private static final Logger log = LoggerFactory.getLogger(WardrobeConfirmationRecovery.class);
    private static final Duration RECENT_ATTEMPT_WINDOW = Duration.ofMinutes(10);
    private final FashionWardrobeOperationRepository operations;
    private volatile WardrobeConfirmationReferenceStore references = new WardrobeConfirmationReferenceStore();
    private volatile FashionWardrobeConfirmationAttemptStore attemptStore =
            FashionWardrobeConfirmationAttemptStore.noop();

    public WardrobeConfirmationRecovery(FashionWardrobeOperationRepository operations) {
        this.operations = operations;
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setReferenceStore(WardrobeConfirmationReferenceStore references) {
        if (references != null) this.references = references;
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setAttemptStore(FashionWardrobeConfirmationAttemptStore attemptStore) {
        if (attemptStore != null) this.attemptStore = attemptStore;
    }

    public Optional<String> recover(String userId, boolean allowRecentReference) {
        List<WardrobeConfirmationRequest.Attempt> attempts = WardrobeConfirmationRequest.attempts(userId);
        if (attempts.isEmpty() && allowRecentReference) attempts = references.recent(userId);
        if (attempts.isEmpty() && allowRecentReference) attempts = durableRecentAttempts(userId);
        if (attempts.isEmpty()) return Optional.empty();
        List<String> results = new ArrayList<>();
        for (var attempt : attempts) {
            String label = "第" + (results.size() + 1) + "项衣物确认：";
            try {
                var receipt = operations.findByOperationId(userId, attempt.operationId());
                if (receipt.isEmpty()) {
                    results.add(label + "尚未查到成功回执，暂时无法确认是否入库，请稍后查询这次操作结果。");
                    continue;
                }
                var operation = receipt.get();
                if (attempt.version() != null && operation.selectedVersion() > 0
                        && attempt.version() != operation.selectedVersion()) {
                    results.add(label + "此前已经按第" + operation.selectedVersion()
                            + "版入库；本次请求的第" + attempt.version() + "版未作为新的确认结果入库。\n"
                            + operation.resultSummary());
                } else {
                    results.add(label + "已确认入库成功"
                            + (operation.selectedVersion() > 0 ? "（第" + operation.selectedVersion() + "版）" : "")
                            + "。\n" + operation.resultSummary());
                }
            } catch (RuntimeException failure) {
                log.warn("Wardrobe confirmation receipt lookup unavailable, type={}",
                        failure.getClass().getSimpleName());
                results.add(label + "暂时无法读取确认结果，请稍后查询；目前无法判断是否入库。");
            }
        }
        return Optional.of("本轮衣物确认结果：\n" + String.join("\n", results));
    }

    private List<WardrobeConfirmationRequest.Attempt> durableRecentAttempts(String userId) {
        try {
            return attemptStore.findRecent(userId,
                    Instant.now().minus(RECENT_ATTEMPT_WINDOW), 8);
        } catch (RuntimeException failure) {
            log.warn("Fashion confirmation attempt lookup unavailable, type={}",
                    failure.getClass().getSimpleName());
            return List.of();
        }
    }
}
