package db.migration;

import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;

public class V26__protect_media_assets extends BaseJavaMigration {
    @Override public void migrate(Context context) throws Exception {
        if (!context.getConnection().getMetaData().getDatabaseProductName().equals("PostgreSQL")) return;
        try (var statement = context.getConnection().createStatement()) {
            for (String table : java.util.List.of("media_assets", "media_deletion_tasks")) {
                statement.execute("ALTER TABLE public." + table + " ENABLE ROW LEVEL SECURITY");
                statement.execute("REVOKE ALL ON TABLE public." + table + " FROM PUBLIC");
                for (String role : java.util.List.of("anon", "authenticated")) {
                    try (var check = context.getConnection().prepareStatement("SELECT 1 FROM pg_roles WHERE rolname = ?")) {
                        check.setString(1, role);
                        try (var rows = check.executeQuery()) {
                            if (rows.next()) statement.execute("REVOKE ALL ON TABLE public." + table + " FROM " + role);
                        }
                    }
                }
            }
        }
    }
}
