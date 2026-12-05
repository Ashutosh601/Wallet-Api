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
    public Wallet createWallet() {
        return walletService.createWallet();
    }

    @GetMapping("/{id}")
    public Wallet getBalance(@PathVariable String id) {
        return walletService.getWallet(id);
    }

    @PostMapping("/{id}/deposits")
    public Wallet deposit(@PathVariable String id, @Valid @RequestBody AmountRequest request) {
        return walletService.deposit(id, request.amountPaise());
    }

    @PostMapping("/transfers")
    public WalletService.TransferResult transfer(@Valid @RequestBody TransferRequest request) {
        return walletService.transfer(request.fromWalletId(), request.toWalletId(), request.amountPaise());
    }

    public record AmountRequest(@Positive long amountPaise) { }
    public record TransferRequest(@NotBlank String fromWalletId, @NotBlank String toWalletId,
                                  @Positive long amountPaise) { }
}
