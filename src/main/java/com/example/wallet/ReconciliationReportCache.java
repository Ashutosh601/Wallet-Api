package com.example.wallet;

import java.util.Optional;
import java.util.UUID;

public interface ReconciliationReportCache {
    Optional<ReconciliationService.Report> get(UUID id);
    void put(ReconciliationService.Report report);
}
