package io.github.yahiasherif002.cited;

import dev.langchain4j.data.document.Document;
import dev.langchain4j.data.document.DocumentSplitter;
import dev.langchain4j.data.document.splitter.DocumentSplitters;
import dev.langchain4j.data.embedding.Embedding;
import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.model.embedding.EmbeddingModel;
import dev.langchain4j.model.embedding.onnx.allminilml6v2q.AllMiniLmL6V2QuantizedEmbeddingModel;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;

@ApplicationScoped
public class Library {

    static final int CHUNK_CHARACTERS = 900;
    static final int CHUNK_OVERLAP = 150;

    private final EmbeddingModel embeddingModel = new AllMiniLmL6V2QuantizedEmbeddingModel();
    private final DocumentSplitter splitter = DocumentSplitters.recursive(CHUNK_CHARACTERS, CHUNK_OVERLAP);

    @Inject
    Db db;

    public record Added(UUID id, int chunks) {}

    public Added add(UUID workspace, String title, String text) {
        List<TextSegment> segments = splitter.split(Document.from(title + "\n\n" + text));
        List<Embedding> embeddings = embeddingModel.embedAll(segments).content();
        return db.inWorkspace(workspace, connection -> {
            UUID id;
            try (PreparedStatement insert =
                    connection.prepareStatement("INSERT INTO documents (title) VALUES (?) RETURNING id")) {
                insert.setString(1, title);
                try (ResultSet row = insert.executeQuery()) {
                    row.next();
                    id = row.getObject(1, UUID.class);
                }
            }
            try (PreparedStatement insert = connection.prepareStatement(
                    "INSERT INTO chunks (document_id, position, content, embedding) VALUES (?, ?, ?, ?::vector)")) {
                for (int position = 0; position < segments.size(); position++) {
                    insert.setObject(1, id);
                    insert.setInt(2, position);
                    insert.setString(3, segments.get(position).text());
                    insert.setString(4, vectorLiteral(embeddings.get(position).vector()));
                    insert.addBatch();
                }
                insert.executeBatch();
            }
            return new Added(id, segments.size());
        });
    }

    public String embed(String text) {
        return vectorLiteral(embeddingModel.embed(text).content().vector());
    }

    static String vectorLiteral(float[] vector) {
        return Arrays.toString(vector);
    }
}
