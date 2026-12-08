package io.github.yahiasherif002.cited;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class MetricsTest {

    private static final Map<String, Integer> RELEVANT = Map.of("a", 1, "b", 1);

    @Test
    void aPerfectRankingScoresOne() {
        assertEquals(1.0, Metrics.ndcg(List.of("a", "b", "x"), RELEVANT, 10), 1e-12);
        assertEquals(1.0, Metrics.recall(List.of("a", "b", "x"), RELEVANT, 10), 1e-12);
        assertEquals(1.0, Metrics.reciprocalRank(List.of("a", "b", "x"), RELEVANT, 10), 1e-12);
    }

    @Test
    void aLaterHitIsDiscountedByTheLogOfItsRank() {
        List<String> ranked = List.of("x", "a", "y", "b");
        double ideal = 1 + 1 / (Math.log(3) / Math.log(2));
        double actual = 1 / (Math.log(3) / Math.log(2)) + 1 / (Math.log(5) / Math.log(2));

        assertEquals(actual / ideal, Metrics.ndcg(ranked, RELEVANT, 10), 1e-12);
        assertEquals(0.5, Metrics.reciprocalRank(ranked, RELEVANT, 10), 1e-12);
        assertEquals(0.5, Metrics.recall(ranked, RELEVANT, 3), 1e-12);
    }

    @Test
    void hitsBelowTheCutoffAndEmptyJudgementsScoreZero() {
        assertEquals(0.0, Metrics.ndcg(List.of("x", "y", "a"), RELEVANT, 2), 1e-12);
        assertEquals(0.0, Metrics.reciprocalRank(List.of("x", "y", "a"), RELEVANT, 2), 1e-12);
        assertEquals(0.0, Metrics.ndcg(List.of("a"), Map.of(), 10), 1e-12);
        assertEquals(0.0, Metrics.recall(List.of("a"), Map.of(), 10), 1e-12);
    }

    @Test
    void gradedJudgementsOrderTheIdealRanking() {
        Map<String, Integer> graded = Map.of("a", 2, "b", 1);
        double ideal = 2 + 1 / (Math.log(3) / Math.log(2));
        double swapped = 1 + 2 / (Math.log(3) / Math.log(2));

        assertEquals(swapped / ideal, Metrics.ndcg(List.of("b", "a"), graded, 10), 1e-12);
    }
}
