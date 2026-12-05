package io.github.ashutosh601.wallet;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import org.springframework.data.domain.Page;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;

import java.time.LocalDate;
import java.util.UUID;

@RestController
@SecurityRequirement(name="bearerAuth")
public class BillingController {
    private final BillingService billing;
    private final WalletAccessService access;
    public BillingController(BillingService billing,WalletAccessService access){this.billing=billing;this.access=access;}

    @PostMapping("/api/customers") @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasRole('ADMIN')")
    public BillingService.CustomerView createCustomer(@Valid @RequestBody CustomerRequest body){
        return billing.createCustomer(new BillingService.NewCustomer(body.displayName(),body.email(),body.walletId()));
    }
    @GetMapping("/api/customers/{id}") public BillingService.CustomerView customer(@PathVariable UUID id,@AuthenticationPrincipal AppPrincipal principal){access.requireCustomer(id,principal);return billing.customer(id);}

    @PostMapping("/api/customers/{id}/invoices") @ResponseStatus(HttpStatus.CREATED)
    public BillingService.InvoiceView createInvoice(@PathVariable UUID id,@Valid @RequestBody InvoiceRequest body,
            @RequestHeader(value="Idempotency-Key",required=false) String key,@AuthenticationPrincipal AppPrincipal principal){
        access.requireCustomer(id,principal);
        return billing.createInvoice(id,new BillingService.NewInvoice(body.amountPaise(),body.description(),body.dueDate()),key);
    }
    @GetMapping("/api/customers/{id}/invoices")
    public Page<BillingService.InvoiceView> invoices(@PathVariable UUID id,@RequestParam(defaultValue="0") int page,
                                                     @RequestParam(defaultValue="20") int size,@AuthenticationPrincipal AppPrincipal principal){access.requireCustomer(id,principal);return billing.invoices(id,page,size);}
    @GetMapping("/api/invoices/{id}") public BillingService.InvoiceView invoice(@PathVariable UUID id,@AuthenticationPrincipal AppPrincipal principal){access.requireInvoice(id,principal);return billing.invoice(id);}
    @PostMapping("/api/invoices/{id}/cancel") public BillingService.InvoiceView cancelInvoice(@PathVariable UUID id,@AuthenticationPrincipal AppPrincipal principal){access.requireInvoice(id,principal);return billing.cancelInvoice(id);}

    @PostMapping("/api/invoices/{id}/payments") @ResponseStatus(HttpStatus.ACCEPTED)
    public BillingService.PaymentView pay(@PathVariable UUID id,@Valid @RequestBody PaymentRequest body,
            @RequestHeader("Idempotency-Key") String key,@AuthenticationPrincipal AppPrincipal principal){
        access.requireInvoice(id,principal);
        return billing.initiatePayment(id,body.outcome(),key);
    }
    @GetMapping("/api/payments/{id}") public BillingService.PaymentView payment(@PathVariable UUID id,@AuthenticationPrincipal AppPrincipal principal){access.requirePayment(id,principal);return billing.payment(id);}
    @PostMapping("/api/payments/{id}/refunds") @ResponseStatus(HttpStatus.ACCEPTED)
    public BillingService.RefundView refund(@PathVariable UUID id,@Valid @RequestBody RefundRequest body,
            @RequestHeader("Idempotency-Key") String key,@AuthenticationPrincipal AppPrincipal principal){
        access.requirePayment(id,principal);
        return billing.refund(id,new BillingService.NewRefund(body.amountPaise(),body.outcome()),key);
    }

    public record CustomerRequest(@NotBlank @Size(max=160) String displayName,@NotBlank @Email @Size(max=254) String email,
                                  @NotBlank String walletId) { }
    public record InvoiceRequest(@Positive long amountPaise,@NotBlank @Size(max=500) String description,
                                 @NotNull LocalDate dueDate) { }
    public record PaymentRequest(@NotNull MockPaymentProvider.Outcome outcome) { }
    public record RefundRequest(@Positive long amountPaise,@NotNull MockPaymentProvider.Outcome outcome) { }
}
