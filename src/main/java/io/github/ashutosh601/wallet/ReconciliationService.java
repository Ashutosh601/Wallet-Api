package io.github.ashutosh601.wallet;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.util.*;

@Service
public class ReconciliationService {
    private final JdbcTemplate jdbc;
    private final ReconciliationReportCache cache;
    public ReconciliationService(JdbcTemplate jdbc,ReconciliationReportCache cache) { this.jdbc = jdbc;this.cache=cache; }

    @Transactional
    public Report reconcile(Request request) {
        UUID batch = UUID.randomUUID();
        jdbc.update("INSERT INTO reconciliation_batches(id,provider,statement_date,total_items,matched_items,discrepancy_count,status) VALUES (?,?,?,0,0,0,'MATCHED')",
                batch, request.provider(), request.statementDate());
        Set<String> references = new HashSet<>();
        int matched = 0, discrepancyCount = 0;
        long statementTotal = 0, matchedTotal = 0;
        for (StatementEntry entry : request.entries()) {
            statementTotal = Math.addExact(statementTotal, entry.amountPaise());
            String status;
            UUID transactionId = null;
            if (!references.add(entry.providerReference())) {
                status = "DUPLICATE_EXTERNAL";
            } else {
                List<Map<String,Object>> rows = jdbc.queryForList("SELECT id, transaction_type, amount_paise FROM wallet_transactions WHERE provider_reference=?", entry.providerReference());
                if (rows.isEmpty()) status = "MISSING_INTERNAL";
                else {
                    Map<String,Object> row = rows.get(0); transactionId = (UUID) row.get("id");
                    if (!entry.amountPaiseEquals(((Number) row.get("amount_paise")).longValue())) status = "AMOUNT_MISMATCH";
                    else if (!entry.transactionType().equals(row.get("transaction_type"))) status = "TYPE_MISMATCH";
                    else status = "MATCHED";
                }
            }
            jdbc.update("INSERT INTO reconciliation_items(batch_id,provider_reference,transaction_type,amount_paise,status,internal_transaction_id) VALUES (?,?,?,?,?,?)",
                    batch, entry.providerReference(), entry.transactionType(), entry.amountPaise(), status, transactionId);
            if ("MATCHED".equals(status)) { matched++; matchedTotal = Math.addExact(matchedTotal, entry.amountPaise()); }
            else { discrepancyCount++; addDiscrepancy(batch, status, entry.providerReference(), transactionId,
                    "Statement entry " + entry.providerReference() + " was classified as " + status); }
        }
        List<Map<String,Object>> internal = jdbc.queryForList("""
                SELECT id, provider_reference FROM wallet_transactions
                WHERE provider_reference IS NOT NULL AND created_at >= ? AND created_at < ?
                ORDER BY id
                """, request.statementDate().atStartOfDay(java.time.ZoneOffset.UTC).toOffsetDateTime(),
                request.statementDate().plusDays(1).atStartOfDay(java.time.ZoneOffset.UTC).toOffsetDateTime());
        for (Map<String,Object> row : internal) {
            String ref = (String) row.get("provider_reference");
            if (!references.contains(ref)) {
                discrepancyCount++;
                addDiscrepancy(batch, "INTERNAL_WITHOUT_EXTERNAL", ref, (UUID) row.get("id"),
                        "Internal transaction " + ref + " is absent from the external statement");
            }
        }
        List<Map<String,Object>> drift = jdbc.queryForList("""
                SELECT w.id, w.balance_paise, COALESCE(sum(CASE WHEN e.entry_type='CREDIT' THEN e.amount_paise ELSE -e.amount_paise END),0) AS ledger_balance
                FROM wallet_accounts w JOIN ledger_accounts a ON a.wallet_id=w.id
                LEFT JOIN ledger_entries e ON e.ledger_account_id=a.id
                GROUP BY w.id,w.balance_paise HAVING w.balance_paise <> COALESCE(sum(CASE WHEN e.entry_type='CREDIT' THEN e.amount_paise ELSE -e.amount_paise END),0)
                """);
        for (Map<String,Object> row : drift) {
            discrepancyCount++;
            addDiscrepancy(batch, "BALANCE_LEDGER_MISMATCH", null, null,
                    "Wallet " + row.get("id") + " balance " + row.get("balance_paise") + " differs from ledger " + row.get("ledger_balance"));
        }
        String status = discrepancyCount == 0 ? "MATCHED" : "DISCREPANCIES";
        jdbc.update("UPDATE reconciliation_batches SET total_items=?,matched_items=?,discrepancy_count=?,status=?,statement_total_paise=?,matched_total_paise=? WHERE id=?",
                request.entries().size(), matched, discrepancyCount, status, statementTotal, matchedTotal, batch);
        return selectReport(batch);
    }

    @Transactional(readOnly = true)
    public Report get(UUID id) {
        return cache.get(id).orElseGet(()->{Report report=selectReport(id);cache.put(report);return report;});
    }
    private Report selectReport(UUID id){
        List<Report> rows = jdbc.query("SELECT id,provider,statement_date,total_items,matched_items,discrepancy_count,status,created_at,statement_total_paise,matched_total_paise FROM reconciliation_batches WHERE id=?",
                (rs,n) -> new Report((UUID) rs.getObject(1), rs.getString(2), rs.getObject(3, LocalDate.class), rs.getInt(4),rs.getInt(5),rs.getInt(6),rs.getString(7),rs.getObject(8,java.time.OffsetDateTime.class).toInstant(),rs.getLong(9),rs.getLong(10)), id);
        if (rows.isEmpty()) throw new ReconciliationNotFoundException(id);
        return rows.get(0);
    }
    public List<Discrepancy> discrepancies(UUID id, int page, int size) {
        get(id);
        if (page<0 || size<1 || size>100) throw new TransactionHistoryController.InvalidPageException();
        return jdbc.query("SELECT discrepancy_type,provider_reference,transaction_id,details FROM reconciliation_discrepancies WHERE batch_id=? ORDER BY id LIMIT ? OFFSET ?",
                (rs,n)->new Discrepancy(rs.getString(1),rs.getString(2),(UUID)rs.getObject(3),rs.getString(4)),id,size,page*size);
    }
    private void addDiscrepancy(UUID batch,String type,String ref,UUID tx,String details) {
        jdbc.update("INSERT INTO reconciliation_discrepancies(batch_id,discrepancy_type,provider_reference,transaction_id,details) VALUES (?,?,?,?,?)",batch,type,ref,tx,details);
    }
    public record StatementEntry(String providerReference, String transactionType, long amountPaise) {
        boolean amountPaiseEquals(long other) { return amountPaise == other; }
    }
    public record Request(String provider, LocalDate statementDate, List<StatementEntry> entries) { }
    public record Report(UUID id,String provider,LocalDate statementDate,int totalItems,int matchedItems,int discrepancyCount,String status,java.time.Instant createdAt,long statementTotalPaise,long matchedTotalPaise) { }
    public record Discrepancy(String type,String providerReference,UUID transactionId,String details) { }
    public static class ReconciliationNotFoundException extends RuntimeException { public ReconciliationNotFoundException(UUID id){super("Reconciliation batch not found: "+id);} }
}
