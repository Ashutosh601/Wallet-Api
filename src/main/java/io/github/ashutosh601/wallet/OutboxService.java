package io.github.ashutosh601.wallet;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import java.util.UUID;

@Service
public class OutboxService {
    private final JdbcTemplate jdbc;private final ObjectMapper mapper;
    public OutboxService(JdbcTemplate jdbc,ObjectMapper mapper){this.jdbc=jdbc;this.mapper=mapper;}
    public UUID record(UUID aggregateId,String type,Object payload){
        UUID eventId=UUID.randomUUID();
        try{jdbc.update("INSERT INTO outbox_events(event_id,aggregate_id,event_type,payload) VALUES (?,?,?,?)",
                eventId,aggregateId,type,mapper.writeValueAsString(payload));}
        catch(JsonProcessingException e){throw new IllegalStateException("Outbox payload cannot be serialized",e);}
        return eventId;
    }
}
