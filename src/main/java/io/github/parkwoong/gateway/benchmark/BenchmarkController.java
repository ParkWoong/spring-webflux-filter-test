package io.github.parkwoong.gateway.benchmark;

import io.github.parkwoong.gateway.history.HistoryRepository;
import org.springframework.context.annotation.Profile;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;
import java.util.List;
import java.util.stream.Collectors;

@Profile("benchmark")
@RestController
public class BenchmarkController {
    private final BenchmarkMetrics metrics;
    private final HistoryRepository repository;

    public BenchmarkController(BenchmarkMetrics metrics, HistoryRepository repository) {
        this.metrics = metrics;
        this.repository = repository;
    }

    @GetMapping("/benchmark/metrics")
    public Map<String, Long> metrics() {
        Map<String, Long> result = metrics.snapshot();
        result.put("rows", repository.count());
        return result;
    }

    @GetMapping("/benchmark/transaction-ids")
    public List<String> transactionIds() {
        return repository.findAll().stream()
                .map(history -> history.getTransactionId())
                .collect(Collectors.toList());
    }
}
