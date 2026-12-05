package io.github.ashutosh601.wallet;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.HexFormat;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

@Component
public class WebhookSignatureService {
    private static final long TOLERANCE_SECONDS=300;
    private final byte[] secret;
    public WebhookSignatureService(@Value("${wallet.security.webhook-secret:}")String secret){this.secret=secret.getBytes(StandardCharsets.UTF_8);}
    @jakarta.annotation.PostConstruct void validateSecret(){if(secret.length<32)throw new IllegalStateException("WALLET_WEBHOOK_SECRET must contain at least 32 bytes");}
    public void verify(PaymentWebhookController.WebhookRequest event,String timestamp,String signature){
        try{
            long seconds=Long.parseLong(timestamp);long delta=Math.abs(Instant.now().getEpochSecond()-seconds);
            if(delta>TOLERANCE_SECONDS||signature==null)throw new InvalidWebhookSignatureException();
            byte[] supplied=HexFormat.of().parseHex(signature);
            if(!MessageDigest.isEqual(mac(canonical(event,seconds)),supplied))throw new InvalidWebhookSignatureException();
        }catch(InvalidWebhookSignatureException e){throw e;}catch(Exception e){throw new InvalidWebhookSignatureException();}
    }
    public String sign(PaymentWebhookController.WebhookRequest event,long timestamp){return HexFormat.of().formatHex(mac(canonical(event,timestamp)));}
    private String canonical(PaymentWebhookController.WebhookRequest e,long ts){
        return e.eventId()+"\n"+e.paymentReference()+"\n"+(e.refundId()==null?"":e.refundId())+"\n"+e.type()+"\n"+e.occurredAt()+"\n"+ts;
    }
    private byte[] mac(String value){try{Mac mac=Mac.getInstance("HmacSHA256");mac.init(new SecretKeySpec(secret,"HmacSHA256"));return mac.doFinal(value.getBytes(StandardCharsets.UTF_8));}catch(Exception e){throw new IllegalStateException("HMAC-SHA256 is unavailable",e);}}
    public static class InvalidWebhookSignatureException extends RuntimeException {public InvalidWebhookSignatureException(){super("Webhook signature is invalid or expired");}}
}
