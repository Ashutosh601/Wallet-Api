package io.github.ashutosh601.wallet;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

import java.time.Instant;
import java.util.UUID;

@RestController
@RequestMapping("/api/wallets")
public class TransactionHistoryController {
    private final WalletAccountRepository wallets;
    private final WalletTransactionRepository transactions;
    public TransactionHistoryController(WalletAccountRepository wallets, WalletTransactionRepository transactions) {
        this.wallets = wallets; this.transactions = transactions;
    }

    @GetMapping("/{id}/transactions")
    public Page<HistoryItem> history(@PathVariable UUID id, @RequestParam(defaultValue="0") int page,
                                     @RequestParam(defaultValue="20") int size) {
        if (page < 0 || size < 1 || size > 100) throw new InvalidPageException();
        if (!wallets.existsById(id)) throw new WalletService.WalletNotFoundException(id.toString());
        return transactions.findHistoryForWallet(id, PageRequest.of(page, size,
                Sort.by(Sort.Direction.DESC, "createdAt").and(Sort.by(Sort.Direction.DESC, "id"))))
                .map(t -> new HistoryItem(t.getId(), t.getType(), t.getSourceWalletId(),
                        t.getDestinationWalletId(), t.getAmountPaise(), t.getProviderReference(), t.getCreatedAt()));
    }
    public record HistoryItem(UUID id, WalletTransactionType type, UUID sourceWalletId,
                              UUID destinationWalletId, long amountPaise, String providerReference, Instant createdAt) { }
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    public static class InvalidPageException extends RuntimeException { }
}
