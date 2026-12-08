package io.github.yahiasherif002.cited;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.quarkus.test.common.QuarkusTestResource;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;

@QuarkusTest
@QuarkusTestResource(PostgresResource.class)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class SearchTest {

    @Inject
    Library library;

    @Inject
    Search search;

    UUID workspace;

    @BeforeAll
    void addDocuments() {
        workspace = PostgresResource.workspace("search");
        library.add(workspace, "Refund policy", "Customers may return any item within 30 days and get their money back.");
        library.add(workspace, "Invoice INV-2291", "Invoice INV-2291 was issued to Northwind for 4,200 EUR.");
        library.add(workspace, "Office hours", "The office is open from nine to five on weekdays.");
        library.add(workspace, "Parking", "Visitors park in bay C behind the warehouse.");
    }

    @Test
    void textSearchFindsAnExactIdentifier() {
        assertEquals("Invoice INV-2291", titles("INV-2291", Search.Mode.TEXT).getFirst());
    }

    @Test
    void vectorSearchFindsAParaphraseThatSharesNoWords() {
        String paraphrase = "reimbursement for a purchase";

        assertEquals(List.of(), titles(paraphrase, Search.Mode.TEXT));
        assertEquals("Refund policy", titles(paraphrase, Search.Mode.VECTOR).getFirst());
        assertEquals("Refund policy", titles(paraphrase, Search.Mode.HYBRID).getFirst());
    }

    @Test
    void hybridSearchRanksADocumentFoundByBothAboveOneFoundByOne() {
        assertEquals("Invoice INV-2291", titles("Northwind invoice", Search.Mode.HYBRID).getFirst());
    }

    @Test
    void aQueryOfStopWordsOrPunctuationReturnsNothingAndDoesNotFail() {
        assertEquals(List.of(), titles("the of and", Search.Mode.TEXT));
        assertEquals(List.of(), titles("'&|!():*\\", Search.Mode.TEXT));
        assertTrue(titles("x'y & (z | !q) :* \\", Search.Mode.HYBRID).size() <= 4);
    }

    @Test
    void fusionRewardsAgreementAndBreaksTiesByIdentifier() {
        Map<Long, Double> fused = Search.fuse(List.of(List.of(1L, 2L, 3L), List.of(3L, 4L)), 10);

        assertEquals(List.of(3L, 1L, 2L, 4L), List.copyOf(fused.keySet()));
        assertEquals(1.0 / 63 + 1.0 / 61, fused.get(3L), 1e-12);
        assertEquals(List.of(3L, 1L), List.copyOf(Search.fuse(List.of(List.of(1L, 2L, 3L), List.of(3L, 4L)), 2).keySet()));
    }

    private List<String> titles(String query, Search.Mode mode) {
        return search.search(workspace, query, mode, 4).stream().map(Search.Hit::title).toList();
    }
}
