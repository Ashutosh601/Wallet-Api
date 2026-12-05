package com.example.wallet;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Positive;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/wallets")
public class WalletController {
    private final WalletService walletService;

    public WalletController(WalletService walletService) {
        this.walletService = walletService;
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public Wallet createWallet(@RequestHeader(value = "Idempotency-Key", required = false) String key) {
        return walletService.createWallet(key);
    }

    @GetMapping("/{id}")
    public Wallet getBalance(@PathVariable String id) {
        return walletService.getWallet(id);
    }

    @PostMapping("/{id}/deposits")
    public Wallet deposit(@PathVariable String id, @Valid @RequestBody AmountRequest request,
                          @RequestHeader(value = "Idempotency-Key", required = false) String key) {
        return walletService.deposit(id, request.amountPaise(), request.providerReference(), key);
    }

    @PostMapping("/transfers")
    public WalletService.TransferResult transfer(@Valid @RequestBody TransferRequest request,
                          @RequestHeader(value = "Idempotency-Key", required = false) String key) {
        return walletService.transfer(request.fromWalletId(), request.toWalletId(), request.amountPaise(),
                request.providerReference(), key);
    }

    public record AmountRequest(@Positive long amountPaise,
                                @jakarta.validation.constraints.Size(max = 255) String providerReference) { }
    public record TransferRequest(@NotBlank String fromWalletId, @NotBlank String toWalletId,
                                  @Positive long amountPaise,
                                  @jakarta.validation.constraints.Size(max = 255) String providerReference) { }
}
