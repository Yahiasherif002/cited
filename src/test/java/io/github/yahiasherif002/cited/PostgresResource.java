package io.github.yahiasherif002.cited;

import io.quarkus.test.common.QuarkusTestResourceLifecycleManager;
import io.smallrye.jwt.build.Jwt;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Map;
import java.util.UUID;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;
import org.testcontainers.utility.MountableFile;
import org.testcontainers.utility.TestcontainersConfiguration;

public class PostgresResource implements QuarkusTestResourceLifecycleManager {

    static final String OWNER = "postgres";
    static final String OWNER_PASSWORD = "owner-only-in-tests";

    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer(
                    DockerImageName.parse("pgvector/pgvector:pg15").asCompatibleSubstituteFor("postgres"))
            .withDatabaseName("cited")
            .withUsername(OWNER)
            .withPassword(OWNER_PASSWORD)
            .withCopyFileToContainer(MountableFile.forHostPath("db/init.sql"), "/docker-entrypoint-initdb.d/init.sql")
            .withReuse(true);

    @Override
    public Map<String, String> start() {
        POSTGRES.start();
        return Map.of(
                "quarkus.datasource.jdbc.url", POSTGRES.getJdbcUrl(),
                "quarkus.datasource.username", "cited_app",
                "quarkus.datasource.password", "cited-dev",
                "quarkus.flyway.username", OWNER,
                "quarkus.flyway.password", OWNER_PASSWORD);
    }

    @Override
    public void stop() {
        if (!TestcontainersConfiguration.getInstance().environmentSupportsReuse()) {
            POSTGRES.stop();
        }
    }

    static Connection owner() throws SQLException {
        return DriverManager.getConnection(POSTGRES.getJdbcUrl(), OWNER, OWNER_PASSWORD);
    }

    static UUID workspace(String name) {
        try (Connection connection = owner();
                PreparedStatement insert =
                        connection.prepareStatement("INSERT INTO workspaces (name) VALUES (?) RETURNING id")) {
            insert.setString(1, name);
            try (ResultSet row = insert.executeQuery()) {
                row.next();
                return row.getObject(1, UUID.class);
            }
        } catch (SQLException failure) {
            throw new IllegalStateException(failure);
        }
    }

    static String token(UUID workspace, String role) {
        return Jwt.claims()
                .issuer("cited")
                .upn(role + "@example.test")
                .groups(role)
                .claim("workspace", workspace.toString())
                .sign();
    }
}
