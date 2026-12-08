package io.github.yahiasherif002.cited;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.quarkus.test.common.QuarkusTestResource;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

@QuarkusTest
@QuarkusTestResource(PostgresResource.class)
@Tag("benchmark")
class BenchmarkTest {

    private static final URI DATASET =
            URI.create("https://public.ukp.informatik.tu-darmstadt.de/thakur/BEIR/datasets/scifact.zip");
    private static final Path DATA = Path.of("data").toAbsolutePath().normalize();
    private static final int CUTOFF = 10;
    private static final double TOLERANCE = 0.01;
    private static final ObjectMapper JSON = new ObjectMapper();

    @Inject
    Library library;

    @Inject
    Search search;

    @Inject
    Db db;

    @Test
    void retrievalQualityOnSciFactDoesNotRegress() throws Exception {
        Path dataset = dataset();
        Indexed indexed = indexed(dataset);
        UUID workspace = indexed.workspace();
        Map<UUID, String> corpus = indexed.corpus();
        Map<String, String> queries = queries(dataset.resolve("queries.jsonl"));
        Map<String, Map<String, Integer>> judgements = judgements(dataset.resolve("qrels").resolve("test.tsv"));
        Properties baseline = new Properties();
        try (InputStream stream = BenchmarkTest.class.getResourceAsStream("/benchmark-baseline.properties")) {
            baseline.load(stream);
        }

        StringBuilder report = new StringBuilder(String.format(
                Locale.ROOT,
                "SciFact (BEIR): %d documents, %d test queries, indexed in %d s%n%n"
                        + "| Mode | nDCG@10 | Recall@10 | MRR@10 | Median query (ms) |%n|---|---|---|---|---|%n",
                corpus.size(), judgements.size(), indexed.seconds()));
        List<String> regressions = new ArrayList<>();
        for (Search.Mode mode : Search.Mode.values()) {
            double ndcg = 0;
            double recall = 0;
            double reciprocalRank = 0;
            List<Long> micros = new ArrayList<>();
            for (Map.Entry<String, Map<String, Integer>> judged : judgements.entrySet()) {
                long before = System.nanoTime();
                List<Search.Hit> hits = search.search(workspace, queries.get(judged.getKey()), mode, Search.CANDIDATES);
                micros.add((System.nanoTime() - before) / 1_000);
                List<String> ranked = hits.stream().map(hit -> corpus.get(hit.documentId())).distinct().toList();
                ndcg += Metrics.ndcg(ranked, judged.getValue(), CUTOFF);
                recall += Metrics.recall(ranked, judged.getValue(), CUTOFF);
                reciprocalRank += Metrics.reciprocalRank(ranked, judged.getValue(), CUTOFF);
            }
            int count = judgements.size();
            micros.sort(null);
            report.append(String.format(
                    Locale.ROOT,
                    "| %s | %.4f | %.4f | %.4f | %.1f |%n",
                    mode.name().toLowerCase(Locale.ROOT),
                    ndcg / count,
                    recall / count,
                    reciprocalRank / count,
                    micros.get(count / 2) / 1000.0));
            double floor = Double.parseDouble(baseline.getProperty(mode.name().toLowerCase(Locale.ROOT)));
            if (ndcg / count < floor - TOLERANCE) {
                regressions.add(String.format(Locale.ROOT, "%s nDCG@10 %.4f is below %.4f", mode, ndcg / count, floor));
            }
        }

        Files.createDirectories(Path.of("target"));
        Files.writeString(Path.of("target", "benchmark.md"), report);
        System.out.println(report);
        assertEquals(List.of(), regressions);
    }

    record Indexed(UUID workspace, Map<UUID, String> corpus, long seconds) {}

    private Indexed indexed(Path dataset) throws IOException {
        Path saved = dataset.resolve("indexed.json");
        if (Files.exists(saved)) {
            Indexed earlier = JSON.readValue(saved.toFile(), Indexed.class);
            int kept = db.inWorkspace(earlier.workspace(), connection -> {
                try (Statement select = connection.createStatement();
                        ResultSet row = select.executeQuery("SELECT count(*) FROM documents")) {
                    row.next();
                    return row.getInt(1);
                }
            });
            if (kept == earlier.corpus().size()) {
                return earlier;
            }
        }
        UUID workspace = PostgresResource.workspace("scifact");
        long started = System.nanoTime();
        Map<UUID, String> corpus = index(workspace, dataset.resolve("corpus.jsonl"));
        Indexed indexed = new Indexed(workspace, corpus, (System.nanoTime() - started) / 1_000_000_000);
        JSON.writeValue(saved.toFile(), indexed);
        return indexed;
    }

    private Map<UUID, String> index(UUID workspace, Path file) throws IOException {
        Map<UUID, String> corpus = new ConcurrentHashMap<>();
        try (Stream<String> lines = Files.lines(file)) {
            lines.parallel().forEach(line -> {
                JsonNode document = read(line);
                UUID id = library.add(workspace, document.path("title").asText(), document.path("text").asText())
                        .id();
                corpus.put(id, document.path("_id").asText());
            });
        }
        return corpus;
    }

    private static Map<String, String> queries(Path file) throws IOException {
        Map<String, String> queries = new HashMap<>();
        for (String line : Files.readAllLines(file)) {
            JsonNode query = read(line);
            queries.put(query.path("_id").asText(), query.path("text").asText());
        }
        return queries;
    }

    private static Map<String, Map<String, Integer>> judgements(Path file) throws IOException {
        Map<String, Map<String, Integer>> judgements = new HashMap<>();
        List<String> lines = Files.readAllLines(file);
        for (String line : lines.subList(1, lines.size())) {
            String[] columns = line.split("\t");
            judgements
                    .computeIfAbsent(columns[0], query -> new HashMap<>())
                    .put(columns[1], Integer.parseInt(columns[2].strip()));
        }
        return judgements;
    }

    private static JsonNode read(String line) {
        try {
            return JSON.readTree(line);
        } catch (IOException invalid) {
            throw new UncheckedIOException(invalid);
        }
    }

    private static Path dataset() throws IOException, InterruptedException {
        Path dataset = DATA.resolve("scifact");
        if (Files.exists(dataset.resolve("corpus.jsonl"))) {
            return dataset;
        }
        Files.createDirectories(DATA);
        HttpResponse<InputStream> response = HttpClient.newHttpClient()
                .send(HttpRequest.newBuilder(DATASET).build(), HttpResponse.BodyHandlers.ofInputStream());
        if (response.statusCode() != 200) {
            throw new IOException("The dataset download returned " + response.statusCode());
        }
        try (ZipInputStream zip = new ZipInputStream(response.body())) {
            for (ZipEntry entry = zip.getNextEntry(); entry != null; entry = zip.getNextEntry()) {
                Path target = DATA.resolve(entry.getName()).normalize();
                if (!target.startsWith(DATA)) {
                    throw new IOException("The archive holds a path outside the data folder: " + entry.getName());
                }
                if (entry.isDirectory()) {
                    Files.createDirectories(target);
                } else {
                    Files.createDirectories(target.getParent());
                    Files.copy(zip, target);
                }
            }
        }
        return dataset;
    }
}
