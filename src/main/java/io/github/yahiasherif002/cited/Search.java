package io.github.yahiasherif002.cited;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@ApplicationScoped
public class Search {

    public enum Mode {
        TEXT,
        VECTOR,
        HYBRID
    }

    public record Hit(long chunkId, UUID documentId, String title, String content, double score) {}

    static final int RRF_K = 60;
    static final int CANDIDATES = 100;

    static final String VECTOR_SQL = "SELECT id FROM chunks ORDER BY embedding <=> ?::vector LIMIT ?";

    // ponytail: BM25 scans the workspace's chunks on every query, because row security keeps PostgreSQL from
    // using a GIN index for @@ (the operator is not leakproof). Measured at about 100 ms for 20,000 chunks;
    // past roughly 100,000 chunks per workspace, move to a BM25 index extension.
    private static final String TEXT_SQL =
            """
            WITH terms AS (
                SELECT lexeme FROM unnest(to_tsvector('english', ?))
            ),
            corpus AS (
                SELECT count(*)::float8 AS size, avg(length(tsv))::float8 AS mean_length, 1.2 AS k1, 0.75 AS b
                FROM chunks
            ),
            matches AS (
                SELECT c.id, length(c.tsv) AS length, word.lexeme, cardinality(word.positions) AS frequency
                FROM chunks c
                CROSS JOIN LATERAL unnest(c.tsv) AS word (lexeme, positions, labels)
                WHERE c.tsv @@ (SELECT string_agg(quote_literal(lexeme), ' | ')::tsquery FROM terms)
                  AND word.lexeme = ANY (ARRAY(SELECT lexeme FROM terms))
            ),
            weights AS (
                SELECT m.lexeme, ln(1 + (corpus.size - count(*) + 0.5) / (count(*) + 0.5)) AS idf
                FROM matches m
                CROSS JOIN corpus
                GROUP BY m.lexeme, corpus.size
            )
            SELECT m.id
            FROM matches m
            JOIN weights w ON w.lexeme = m.lexeme
            CROSS JOIN corpus
            GROUP BY m.id, m.length, corpus.mean_length, corpus.k1, corpus.b
            ORDER BY sum(w.idf * m.frequency * (corpus.k1 + 1)
                         / (m.frequency + corpus.k1 * (1 - corpus.b + corpus.b * m.length / corpus.mean_length))) DESC,
                     m.id
            LIMIT ?
            """;

    private static final String FETCH_SQL =
            """
            SELECT c.id, c.document_id, d.title, c.content
            FROM chunks c JOIN documents d ON d.id = c.document_id
            WHERE c.id = ANY (?)
            """;

    @Inject
    Db db;

    @Inject
    Library library;

    public List<Hit> search(UUID workspace, String query, Mode mode, int limit) {
        String embedding = mode == Mode.TEXT ? null : library.embed(query);
        return db.inWorkspace(workspace, connection -> {
            List<List<Long>> rankings = new ArrayList<>();
            if (mode != Mode.TEXT) {
                try (Statement statement = connection.createStatement()) {
                    statement.execute("SET LOCAL hnsw.iterative_scan = strict_order");
                }
                rankings.add(ids(connection, VECTOR_SQL, embedding));
            }
            if (mode != Mode.VECTOR) {
                rankings.add(ids(connection, TEXT_SQL, query));
            }
            return fetch(connection, fuse(rankings, limit));
        });
    }

    static Map<Long, Double> fuse(List<List<Long>> rankings, int limit) {
        Map<Long, Double> scores = new HashMap<>();
        for (List<Long> ranking : rankings) {
            for (int rank = 0; rank < ranking.size(); rank++) {
                scores.merge(ranking.get(rank), 1.0 / (RRF_K + rank + 1), Double::sum);
            }
        }
        Map<Long, Double> best = new LinkedHashMap<>();
        scores.entrySet().stream()
                .sorted(Map.Entry.<Long, Double>comparingByValue(Comparator.reverseOrder())
                        .thenComparing(Map.Entry.comparingByKey()))
                .limit(limit)
                .forEach(entry -> best.put(entry.getKey(), entry.getValue()));
        return best;
    }

    private static List<Long> ids(Connection connection, String sql, String parameter) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, parameter);
            statement.setInt(2, CANDIDATES);
            List<Long> ids = new ArrayList<>();
            try (ResultSet rows = statement.executeQuery()) {
                while (rows.next()) {
                    ids.add(rows.getLong(1));
                }
            }
            return ids;
        }
    }

    private static List<Hit> fetch(Connection connection, Map<Long, Double> scores) throws SQLException {
        Map<Long, Hit> found = new HashMap<>();
        try (PreparedStatement statement = connection.prepareStatement(FETCH_SQL)) {
            statement.setArray(1, connection.createArrayOf("bigint", scores.keySet().toArray()));
            try (ResultSet rows = statement.executeQuery()) {
                while (rows.next()) {
                    long id = rows.getLong(1);
                    found.put(id, new Hit(id, rows.getObject(2, UUID.class), rows.getString(3), rows.getString(4),
                            scores.get(id)));
                }
            }
        }
        return scores.keySet().stream().map(found::get).toList();
    }
}
