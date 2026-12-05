package io.github.ashutosh601.wallet;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Positive;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;

@RestController
@SecurityRequirement(name="bearerAuth")
@RequestMapping("/api/wallets")
public class WalletController {
    private final WalletService walletService;
    private final WalletAccessService walletAccess;

    public WalletController(WalletService walletService,WalletAccessService walletAccess) {
        this.walletService = walletService;
        this.walletAccess=walletAccess;
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public Wallet createWallet(@RequestHeader(value="Idempotency-Key",required=false) String key,
                               @AuthenticationPrincipal AppPrincipal principal) {
        return walletAccess.createFor(principal,key);
    }

    @GetMapping("/{id}")
    public Wallet getBalance(@PathVariable String id,@AuthenticationPrincipal AppPrincipal principal) {
        walletAccess.requireWallet(parseUuid(id),principal);
        return walletService.getWallet(id);
    }

    @PostMapping("/{id}/deposits")
    public Wallet deposit(@PathVariable String id, @Valid @RequestBody AmountRequest request,
                          @RequestHeader(value = "Idempotency-Key", required = false) String key,
                          @AuthenticationPrincipal AppPrincipal principal) {
        walletAccess.requireWallet(parseUuid(id),principal);
        return walletService.deposit(id, request.amountPaise(), request.providerReference(), key);
    }

    @PostMapping("/transfers")
    public WalletService.TransferResult transfer(@Valid @RequestBody TransferRequest request,
                          @RequestHeader(value = "Idempotency-Key", required = false) String key,
                          @AuthenticationPrincipal AppPrincipal principal) {
        walletAccess.requireWallet(parseUuid(request.fromWalletId()),principal);
        walletAccess.requireWallet(parseUuid(request.toWalletId()),principal);
        return walletService.transfer(request.fromWalletId(), request.toWalletId(), request.amountPaise(),
                request.providerReference(), key);
    }

    public record AmountRequest(@Positive long amountPaise,
                                @jakarta.validation.constraints.Size(max = 255) String providerReference) { }
    public record TransferRequest(@NotBlank String fromWalletId, @NotBlank String toWalletId,
                                  @Positive long amountPaise,
                                  @jakarta.validation.constraints.Size(max = 255) String providerReference) { }
    private java.util.UUID parseUuid(String id){try{return java.util.UUID.fromString(id);}catch(IllegalArgumentException e){throw new WalletService.WalletNotFoundException(id);}}
}
