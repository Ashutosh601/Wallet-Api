package io.github.ashutosh601.wallet;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import java.util.Optional;
import java.util.UUID;

@Component
@ConditionalOnProperty(name="wallet.cache.redis-enabled",havingValue="false",matchIfMissing=true)
public class NoOpReconciliationReportCache implements ReconciliationReportCache {
    public Optional<ReconciliationService.Report> get(UUID id){return Optional.empty();}
    public void put(ReconciliationService.Report report){ }
}
