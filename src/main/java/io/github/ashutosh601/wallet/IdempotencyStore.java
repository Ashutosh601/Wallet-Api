package io.github.ashutosh601.wallet;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

@Component
public class IdempotencyStore {
    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;

    public IdempotencyStore(JdbcTemplate jdbc, ObjectMapper mapper) {
        this.jdbc = jdbc;
        this.mapper = mapper;
    }

    public <T> T execute(String key, String operation, Object request, Class<T> responseType,
                         int status, java.util.function.Supplier<T> action) {
        if (key == null) return action.get();
        if (key.isBlank() || key.length() > 255) throw new InvalidIdempotencyKeyException();
        String hash = hash(request);
        int inserted = jdbc.update("""
                INSERT INTO idempotency_records(idempotency_key, operation, request_hash, created_at, expires_at)
                VALUES (?, ?, ?, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP + INTERVAL '24 hours')
                ON CONFLICT(idempotency_key) DO UPDATE SET operation=EXCLUDED.operation,
                  request_hash=EXCLUDED.request_hash, response_status=NULL, response_body=NULL,
                  created_at=CURRENT_TIMESTAMP, expires_at=EXCLUDED.expires_at
                WHERE idempotency_records.expires_at <= CURRENT_TIMESTAMP
                """, key, operation, hash);
        if (inserted == 0) {
            IdempotencyRow row = jdbc.queryForObject("""
                    SELECT operation, request_hash, response_status, response_body
                    FROM idempotency_records WHERE idempotency_key=? FOR UPDATE
                    """, (rs, n) -> new IdempotencyRow(rs.getString(1), rs.getString(2),
                    (Integer) rs.getObject(3), rs.getString(4)), key);
            if (!operation.equals(row.operation) || !hash.equals(row.hash)) {
                throw new IdempotencyConflictException();
            }
            if (row.status == null) throw new IllegalStateException("Committed idempotency record has no response");
            try { return mapper.readValue(row.body, responseType); }
            catch (JsonProcessingException e) { throw new IllegalStateException("Stored response cannot be read", e); }
        }
        T result = action.get();
        try {
            jdbc.update("UPDATE idempotency_records SET response_status=?, response_body=? WHERE idempotency_key=?",
                    status, mapper.writeValueAsString(result), key);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Response cannot be stored", e);
        }
        return result;
    }

    private String hash(Object request) {
        try {
            byte[] bytes = mapper.writeValueAsBytes(request);
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (JsonProcessingException | NoSuchAlgorithmException e) {
            throw new IllegalStateException("Request cannot be fingerprinted", e);
        }
    }

    private record IdempotencyRow(String operation, String hash, Integer status, String body) { }

    public static class IdempotencyConflictException extends RuntimeException {
        public IdempotencyConflictException() { super("Idempotency key was already used for a different request"); }
    }
    public static class InvalidIdempotencyKeyException extends RuntimeException {
        public InvalidIdempotencyKeyException() { super("Idempotency-Key must contain 1 to 255 nonblank characters"); }
    }
}
