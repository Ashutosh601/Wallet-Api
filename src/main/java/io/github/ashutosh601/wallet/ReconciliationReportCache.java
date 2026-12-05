package io.github.ashutosh601.wallet;

import java.util.Optional;
import java.util.UUID;

public interface ReconciliationReportCache {
    Optional<ReconciliationService.Report> get(UUID id);
    void put(ReconciliationService.Report report);
}
