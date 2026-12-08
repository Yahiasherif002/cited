package io.github.yahiasherif002.cited;

import io.quarkus.runtime.StartupEvent;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.event.Observes;
import jakarta.inject.Inject;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.UUID;
import javax.sql.DataSource;

@ApplicationScoped
public class Db {

    public interface Work<T> {
        T run(Connection connection) throws SQLException;
    }

    @Inject
    DataSource dataSource;

    void refuseRoleThatBypassesRowSecurity(@Observes StartupEvent event) throws SQLException {
        try (Connection connection = dataSource.getConnection()) {
            if (bypassesRowSecurity(connection)) {
                throw new IllegalStateException(
                        "The database role bypasses row-level security, so workspaces would not be isolated. "
                                + "Connect as a role without SUPERUSER and BYPASSRLS.");
            }
        }
    }

    static boolean bypassesRowSecurity(Connection connection) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                        "SELECT rolsuper OR rolbypassrls FROM pg_roles WHERE rolname = current_user");
                ResultSet row = statement.executeQuery()) {
            row.next();
            return row.getBoolean(1);
        }
    }

    public <T> T inWorkspace(UUID workspace, Work<T> work) {
        try (Connection connection = dataSource.getConnection()) {
            connection.setAutoCommit(false);
            try {
                try (PreparedStatement statement =
                        connection.prepareStatement("SELECT set_config('app.workspace_id', ?, true)")) {
                    statement.setString(1, workspace.toString());
                    statement.execute();
                }
                T result = work.run(connection);
                connection.commit();
                return result;
            } catch (SQLException | RuntimeException failure) {
                connection.rollback();
                throw failure;
            } finally {
                connection.setAutoCommit(true);
            }
        } catch (SQLException failure) {
            throw new IllegalStateException(failure);
        }
    }
}
