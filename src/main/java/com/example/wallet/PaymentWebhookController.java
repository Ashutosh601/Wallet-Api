package com.example.wallet;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.UUID;

@RestController
@RequestMapping("/api/webhooks/mock-payments")
public class PaymentWebhookController {
    private final PaymentWebhookService webhooks;
    public PaymentWebhookController(PaymentWebhookService webhooks){this.webhooks=webhooks;}
    @PostMapping public PaymentWebhookService.WebhookResult accept(@Valid @RequestBody WebhookRequest request){
        return webhooks.handle(new PaymentWebhookService.Webhook(request.eventId(),request.paymentReference(),
                request.refundId(),request.type(),request.occurredAt()));
    }
    public record WebhookRequest(@NotBlank @Size(max=255) String eventId,@NotBlank @Size(max=255) String paymentReference,
                                 UUID refundId,@NotNull PaymentWebhookService.EventType type,@NotNull Instant occurredAt) { }
}
