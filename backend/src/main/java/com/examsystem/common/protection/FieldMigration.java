package com.examsystem.common.protection;

import org.flywaydb.core.Flyway;
import org.springframework.boot.autoconfigure.flyway.FlywayMigrationStrategy;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.ArrayList;

/** V16 creates the columns. Protect legacy rows before Hibernate or HTTP requests can use the database. */
@Component
public final class FieldMigration implements FlywayMigrationStrategy {
    private static final String CHECK = "field_encryption_state.key_check";
    private final FieldCipher cipher;

    public FieldMigration(FieldCipher cipher) {
        this.cipher = cipher;
    }

    @Override
    public void migrate(Flyway flyway) {
        flyway.migrate();
        var source = flyway.getConfiguration().getDataSource();
        var jdbc = new JdbcTemplate(source);
        var tx = new TransactionTemplate(new DataSourceTransactionManager(source));
        tx.executeWithoutResult(status -> {
            String check = jdbc.queryForObject(
                    "SELECT key_check FROM field_encryption_state WHERE id = 1 FOR UPDATE", String.class);
            if (check != null) {
                if (!cipher.enabled() || !"v1".equals(cipher.decrypt(CHECK, check))) {
                    throw new IllegalStateException("The database requires its original EXAM_FIELD_KEY");
                }
                return;
            }
            if (!cipher.enabled()) return;
            boolean h2 = Boolean.TRUE.equals(jdbc.execute((ConnectionCallback<Boolean>) connection ->
                    connection.getMetaData().getDatabaseProductName().equals("H2")));
            for (ProtectedColumn field : ProtectedColumn.values()) {
                migrateColumn(jdbc, field, h2);
            }
            jdbc.update("UPDATE field_encryption_state SET key_check=? WHERE id=1", cipher.encrypt(CHECK, "v1"));
        });
    }

    private void migrateColumn(JdbcTemplate jdbc, ProtectedColumn field, boolean h2) {
        // Identifiers are constants from ProtectedColumn, never supplied by a request.
        boolean phone = field == ProtectedColumn.PHONE;
        String select = "SELECT id, " + field.column + " FROM " + field.table + " WHERE "
                + field.column + " IS NOT NULL AND id > ? ORDER BY id LIMIT ?";
        String value = field.json ? (h2 ? "? FORMAT JSON" : "CAST(? AS jsonb)") : "?";
        String update = "UPDATE " + field.table + " SET " + field.column + "=" + value
                + (phone ? ", phone_lookup=?" : "") + " WHERE id=?";
        String lastId = "";
        while (true) {
            var batch = new ArrayList<Object[]>();
            jdbc.query(select, row -> {
                String plain = row.getString(2);
                String encrypted = field.encode(cipher, plain);
                if (!plain.equals(field.decode(cipher, encrypted))) {
                    throw new IllegalStateException("Could not verify encrypted field " + field.column);
                }
                if (phone) batch.add(new Object[]{encrypted, cipher.phoneIndex(plain), row.getString(1)});
                else batch.add(new Object[]{encrypted, row.getString(1)});
            }, lastId, field == ProtectedColumn.PREVIEW ? 1 : 200);
            if (batch.isEmpty()) return;
            jdbc.batchUpdate(update, batch);
            lastId = (String) batch.get(batch.size() - 1)[phone ? 2 : 1];
        }
    }
}
