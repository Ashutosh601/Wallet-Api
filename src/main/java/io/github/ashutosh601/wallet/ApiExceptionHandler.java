package io.github.ashutosh601.wallet;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@RestControllerAdvice
public class ApiExceptionHandler {
    @ExceptionHandler(WalletService.WalletNotFoundException.class)
    ResponseEntity<ErrorResponse> walletNotFound(WalletService.WalletNotFoundException exception) {
        return response(HttpStatus.NOT_FOUND, exception.getMessage());
    }

    @ExceptionHandler({WalletService.InvalidAmountException.class, WalletService.SelfTransferException.class,
            MethodArgumentNotValidException.class, org.springframework.http.converter.HttpMessageNotReadableException.class})
    ResponseEntity<ErrorResponse> badRequest(Exception exception) {
        String message = exception instanceof WalletService.InvalidAmountException
                || exception instanceof WalletService.SelfTransferException
                ? exception.getMessage() : "Request contains invalid or missing fields";
        return response(HttpStatus.BAD_REQUEST, message);
    }

    @ExceptionHandler(WalletService.InsufficientBalanceException.class)
    ResponseEntity<ErrorResponse> insufficientBalance(WalletService.InsufficientBalanceException exception) {
        return response(HttpStatus.CONFLICT, exception.getMessage());
    }

    @ExceptionHandler(IdempotencyStore.IdempotencyConflictException.class)
    ResponseEntity<ErrorResponse> idempotencyConflict(IdempotencyStore.IdempotencyConflictException exception) {
        return response(HttpStatus.CONFLICT, exception.getMessage());
    }

    @ExceptionHandler(IdempotencyStore.InvalidIdempotencyKeyException.class)
    ResponseEntity<ErrorResponse> invalidIdempotencyKey(IdempotencyStore.InvalidIdempotencyKeyException exception) {
        return response(HttpStatus.BAD_REQUEST, exception.getMessage());
    }

    @ExceptionHandler(ReconciliationService.ReconciliationNotFoundException.class)
    ResponseEntity<ErrorResponse> reconciliationNotFound(ReconciliationService.ReconciliationNotFoundException exception) {
        return response(HttpStatus.NOT_FOUND, exception.getMessage());
    }

    @ExceptionHandler({BillingService.CustomerNotFoundException.class, BillingService.InvoiceNotFoundException.class,
            BillingService.PaymentNotFoundException.class, BillingService.RefundNotFoundException.class})
    ResponseEntity<ErrorResponse> billingNotFound(RuntimeException exception) {
        return response(HttpStatus.NOT_FOUND, exception.getMessage());
    }

    @ExceptionHandler({BillingService.BillingConflictException.class, BillingService.DuplicateCustomerException.class,
            PaymentWebhookService.WebhookConflictException.class})
    ResponseEntity<ErrorResponse> billingConflict(RuntimeException exception) {
        return response(HttpStatus.CONFLICT, exception.getMessage());
    }

    @ExceptionHandler(PaymentWebhookService.InvalidWebhookException.class)
    ResponseEntity<ErrorResponse> invalidWebhook(PaymentWebhookService.InvalidWebhookException exception) {
        return response(HttpStatus.BAD_REQUEST, exception.getMessage());
    }

    @ExceptionHandler({AuthService.InvalidCredentialsException.class,TokenService.InvalidTokenException.class,
            WebhookSignatureService.InvalidWebhookSignatureException.class})
    ResponseEntity<ErrorResponse> unauthorized(RuntimeException exception){
        return response(HttpStatus.UNAUTHORIZED,exception.getMessage());
    }

    @ExceptionHandler(AuthService.WeakPasswordException.class)
    ResponseEntity<ErrorResponse> weakPassword(AuthService.WeakPasswordException exception){
        return response(HttpStatus.BAD_REQUEST,exception.getMessage());
    }

    @ExceptionHandler({AuthService.AuthConflictException.class,WalletAccessService.OwnershipDeniedException.class})
    ResponseEntity<ErrorResponse> accessConflict(RuntimeException exception){
        HttpStatus status=exception instanceof WalletAccessService.OwnershipDeniedException?HttpStatus.FORBIDDEN:HttpStatus.CONFLICT;
        return response(status,exception.getMessage());
    }

    @ExceptionHandler(AuthController.LoginRateLimitedException.class)
    ResponseEntity<ErrorResponse> rateLimited(AuthController.LoginRateLimitedException exception){
        return response(HttpStatus.TOO_MANY_REQUESTS,exception.getMessage());
    }

    @ExceptionHandler(IdempotentEventReceiptService.EventPayloadConflictException.class)
    ResponseEntity<ErrorResponse> eventConflict(IdempotentEventReceiptService.EventPayloadConflictException exception){
        return response(HttpStatus.CONFLICT,exception.getMessage());
    }

    @ExceptionHandler(ArithmeticException.class)
    ResponseEntity<ErrorResponse> overflow(ArithmeticException exception) {
        return response(HttpStatus.CONFLICT, "Wallet balance would exceed the maximum supported amount");
    }

    private ResponseEntity<ErrorResponse> response(HttpStatus status, String message) {
        return ResponseEntity.status(status).body(new ErrorResponse(status.value(), message));
    }

    public record ErrorResponse(int status, String message) { }
}
