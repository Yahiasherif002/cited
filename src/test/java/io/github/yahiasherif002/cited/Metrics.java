package io.github.yahiasherif002.cited;

import java.util.Comparator;
import java.util.List;
import java.util.Map;

final class Metrics {

    private Metrics() {}

    static double ndcg(List<String> ranked, Map<String, Integer> relevance, int cutoff) {
        double ideal = discounted(
                relevance.values().stream().sorted(Comparator.reverseOrder()).limit(cutoff).toList());
        if (ideal == 0) {
            return 0;
        }
        List<Integer> gains = ranked.stream().limit(cutoff).map(id -> relevance.getOrDefault(id, 0)).toList();
        return discounted(gains) / ideal;
    }

    static double recall(List<String> ranked, Map<String, Integer> relevance, int cutoff) {
        long relevant = relevance.values().stream().filter(gain -> gain > 0).count();
        if (relevant == 0) {
            return 0;
        }
        long found = ranked.stream().limit(cutoff).filter(id -> relevance.getOrDefault(id, 0) > 0).count();
        return (double) found / relevant;
    }

    static double reciprocalRank(List<String> ranked, Map<String, Integer> relevance, int cutoff) {
        for (int rank = 0; rank < Math.min(cutoff, ranked.size()); rank++) {
            if (relevance.getOrDefault(ranked.get(rank), 0) > 0) {
                return 1.0 / (rank + 1);
            }
        }
        return 0;
    }

    private static double discounted(List<Integer> gains) {
        double total = 0;
        for (int rank = 0; rank < gains.size(); rank++) {
            total += gains.get(rank) / (Math.log(rank + 2) / Math.log(2));
        }
        return total;
    }
}
