package io.github.ashutosh601.wallet;

import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.UUID;

@Service
public class IdempotentEventReceiptService {
    private static final String CONSUMER="wallet-audit";
    private final JdbcTemplate jdbc;
    public IdempotentEventReceiptService(JdbcTemplate jdbc){this.jdbc=jdbc;}
    @Transactional
    public boolean consume(UUID eventId,String payload){
        String hash=hash(payload);
        int inserted=jdbc.update("INSERT INTO event_consumer_receipts(consumer_name,event_id,payload_hash) VALUES (?,?,?) ON CONFLICT DO NOTHING",CONSUMER,eventId,hash);
        if(inserted==1)return true;
        String existing=jdbc.queryForObject("SELECT payload_hash FROM event_consumer_receipts WHERE consumer_name=? AND event_id=?",String.class,CONSUMER,eventId);
        if(!hash.equals(existing))throw new EventPayloadConflictException(eventId);
        return false;
    }
    private static String hash(String payload){try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(payload.getBytes(StandardCharsets.UTF_8)));}
        catch(Exception e){throw new IllegalStateException("SHA-256 is unavailable",e);}}
    public static class EventPayloadConflictException extends RuntimeException{
        public EventPayloadConflictException(UUID id){super("Event id was reused with a different payload: "+id);}
    }
}
