package com.weepwood.imgapi.service;

import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowCallbackHandler;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;

/** The same pooled connection holds the governance lock until the read-only statement completes. */
@Component
public class DatabaseCheckQuery {
    private final JdbcTemplate jdbc;
    private final PlatformTransactionManager transactions;
    private final CensusExecutionGate gate;
    private final String preflight;
    private final String summary;

    public DatabaseCheckQuery(JdbcTemplate jdbc, PlatformTransactionManager transactions,
                              CensusExecutionGate gate) throws IOException {
        this.jdbc = jdbc;
        this.transactions = transactions;
        this.gate = gate;
        preflight = new ClassPathResource("governance/readiness.sql").getContentAsString(StandardCharsets.UTF_8);
        summary = new ClassPathResource("governance/summary.sql").getContentAsString(StandardCharsets.UTF_8);
    }

    List<DatabaseCheckReport.Finding> execute(DatabaseCheckService.Run run, int budgetSeconds) {
        var tx = new TransactionTemplate(transactions);
        tx.setReadOnly(true);
        tx.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        tx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        tx.setTimeout(budgetSeconds);
        return tx.execute(status -> {
            jdbc.execute("SET TRANSACTION READ ONLY");
            jdbc.execute("SET LOCAL search_path = pg_catalog, app");
            jdbc.execute("SET LOCAL row_security = off");
            jdbc.execute("SET LOCAL lock_timeout = '1s'");
            jdbc.execute("SET LOCAL statement_timeout = '15s'");
            jdbc.execute("SET LOCAL max_parallel_workers_per_gather = 0");
            gate.acquire();
            var checks = new LinkedHashMap<String,String>();
            try {
                jdbc.query(preflight, run::bind, (RowCallbackHandler) rs -> {
                    if (checks.put(rs.getString(1), rs.getString(2)) != null)
                        throw new IllegalStateException("预检项重复");
                });
            } finally {
                run.unbind();
            }
            run.checked(DatabaseCheckReport.guards(checks), checks.containsValue("STOP"));
            // A single statement sees a single snapshot across all five sources.
            jdbc.execute("SET LOCAL statement_timeout = '" + budgetSeconds + "s'");
            var rows = new ArrayList<DatabaseCheckReport.Observation>();
            try {
                jdbc.query(summary, run::bind, (RowCallbackHandler) rs -> {
                    long count = rs.getLong("row_count");
                    if (rs.wasNull() || rows.size() >= 512) throw new DatabaseCheckReport.Incomplete();
                    rows.add(new DatabaseCheckReport.Observation(rs.getString("source"), rs.getString("scope"),
                            rs.getString("link_state"), rs.getString("finding"), count));
                });
            } finally {
                run.unbind();
            }
            return DatabaseCheckReport.validate(rows);
        });
    }
}
