package io.github.ashutosh601.wallet;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;

@RestController
@SecurityRequirement(name="bearerAuth")
@RequestMapping("/api/reconciliations")
public class ReconciliationController {
    private final ReconciliationService service;
    public ReconciliationController(ReconciliationService service) { this.service = service; }
    @PostMapping public ReconciliationService.Report reconcile(@Valid @RequestBody ReconcileRequest request) {
        return service.reconcile(new ReconciliationService.Request(request.provider(), request.statementDate(), request.entries().stream()
                .map(e -> new ReconciliationService.StatementEntry(e.providerReference(), e.transactionType(), e.amountPaise())).toList()));
    }
    @GetMapping("/{id}") public ReconciliationService.Report report(@PathVariable UUID id) { return service.get(id); }
    @GetMapping("/{id}/discrepancies") public List<ReconciliationService.Discrepancy> discrepancies(
            @PathVariable UUID id,@RequestParam(defaultValue="0") int page,@RequestParam(defaultValue="20") int size) {
        return service.discrepancies(id,page,size);
    }
    public record ReconcileRequest(@NotBlank @Size(max=100) String provider,@NotNull LocalDate statementDate,
                                  @NotNull List<@Valid Entry> entries) { }
    public record Entry(@NotBlank @Size(max=255) String providerReference,@NotBlank String transactionType,
                        @Positive long amountPaise) { }
}
