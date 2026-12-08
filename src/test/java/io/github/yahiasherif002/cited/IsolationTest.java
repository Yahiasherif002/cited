package io.github.yahiasherif002.cited;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.quarkus.test.common.QuarkusTestResource;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;

@QuarkusTest
@QuarkusTestResource(PostgresResource.class)
class IsolationTest {

    @Inject
    Db db;

    @Inject
    Library library;

    @Inject
    Search search;

    @Inject
    DataSource dataSource;

    @Test
    void aWorkspaceSeesOnlyItsOwnRows() {
        UUID first = PostgresResource.workspace("first");
        UUID second = PostgresResource.workspace("second");
        library.add(first, "Payroll calendar", "Salaries are paid on the 25th of each month.");
        library.add(second, "Travel policy", "Flights over six hours may be booked in premium economy.");

        assertEquals(List.of("Payroll calendar"), titles(first));
        assertEquals(List.of("Travel policy"), titles(second));
        assertEquals(1, (int) db.inWorkspace(first, connection -> count(connection, "chunks")));
    }

    @Test
    void withoutAWorkspaceNothingIsVisible() throws SQLException {
        UUID workspace = PostgresResource.workspace("unset");
        library.add(workspace, "Board minutes", "The board approved the budget.");

        try (Connection connection = dataSource.getConnection()) {
            assertEquals(0, count(connection, "documents"));

            connection.setAutoCommit(false);
            try (PreparedStatement set = connection.prepareStatement("SELECT set_config('app.workspace_id', ?, true)")) {
                set.setString(1, workspace.toString());
                set.execute();
            }
            assertEquals(1, count(connection, "documents"));
            connection.commit();
            connection.setAutoCommit(true);

            assertEquals(0, count(connection, "documents"));
        }
    }

    @Test
    void aRowCannotBeWrittenIntoAnotherWorkspace() {
        UUID mine = PostgresResource.workspace("mine");
        UUID theirs = PostgresResource.workspace("theirs");

        IllegalStateException refused = assertThrows(IllegalStateException.class, () -> db.inWorkspace(mine, connection -> {
            try (PreparedStatement insert =
                    connection.prepareStatement("INSERT INTO documents (workspace_id, title) VALUES (?, 'planted')")) {
                insert.setObject(1, theirs);
                return insert.executeUpdate();
            }
        }));

        assertEquals("42501", ((SQLException) refused.getCause()).getSQLState());
        assertEquals(List.of(), titles(theirs));
    }

    @Test
    void theApplicationRoleCannotBypassRowSecurity() throws SQLException {
        try (Connection application = dataSource.getConnection();
                Connection owner = PostgresResource.owner()) {
            assertFalse(Db.bypassesRowSecurity(application));
            assertTrue(Db.bypassesRowSecurity(owner));
        }
    }

    @Test
    void theApplicationRoleCannotListWorkspaces() throws SQLException {
        try (Connection connection = dataSource.getConnection()) {
            SQLException refused = assertThrows(SQLException.class, () -> count(connection, "workspaces"));
            assertEquals("42501", refused.getSQLState());
        }
    }

    @Test
    void vectorSearchFillsTheLimitWhenAnotherWorkspaceHoldsTheNearestRows() {
        UUID large = PostgresResource.workspace("large");
        UUID small = PostgresResource.workspace("small");
        for (int number = 0; number < 120; number++) {
            library.add(large, "Refund case " + number, "The customer asked for a refund of order " + number + ".");
        }
        for (String fruit : List.of("apples", "pears", "plums", "figs", "dates")) {
            library.add(small, "Orchard notes on " + fruit, "This season the " + fruit + " ripened late.");
        }
        String refundQuestion = library.embed("refund for an order");

        assertEquals(0, nearest(small, refundQuestion, "off").size());
        assertEquals(5, nearest(small, refundQuestion, "strict_order").size());
        assertEquals(5, search.search(small, "refund for an order", Search.Mode.VECTOR, 5).size());
    }

    private List<Long> nearest(UUID workspace, String embedding, String iterativeScan) {
        return db.inWorkspace(workspace, connection -> {
            try (Statement settings = connection.createStatement()) {
                settings.execute("SET LOCAL enable_sort = off");
                settings.execute("SET LOCAL hnsw.iterative_scan = " + iterativeScan);
            }
            List<Long> ids = new ArrayList<>();
            try (PreparedStatement select = connection.prepareStatement(Search.VECTOR_SQL)) {
                select.setString(1, embedding);
                select.setInt(2, 5);
                try (ResultSet rows = select.executeQuery()) {
                    while (rows.next()) {
                        ids.add(rows.getLong(1));
                    }
                }
            }
            return ids;
        });
    }

    private List<String> titles(UUID workspace) {
        return db.inWorkspace(workspace, connection -> {
            List<String> titles = new ArrayList<>();
            try (Statement select = connection.createStatement();
                    ResultSet rows = select.executeQuery("SELECT title FROM documents ORDER BY title")) {
                while (rows.next()) {
                    titles.add(rows.getString(1));
                }
            }
            return titles;
        });
    }

    private static int count(Connection connection, String table) throws SQLException {
        try (Statement select = connection.createStatement();
                ResultSet row = select.executeQuery("SELECT count(*) FROM " + table)) {
            row.next();
            return row.getInt(1);
        }
    }
}
