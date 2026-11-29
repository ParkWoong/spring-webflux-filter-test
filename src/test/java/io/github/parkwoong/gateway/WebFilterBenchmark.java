package io.github.parkwoong.gateway;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.parkwoong.gateway.benchmark.BenchmarkMetrics;
import io.github.parkwoong.gateway.filter.HistoryLogger;
import io.github.parkwoong.gateway.history.HistoryRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.reactive.server.WebTestClient;

import java.nio.file.Files;
import java.nio.file.Paths;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.HashSet;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** Runs against the real WebFlux filter chain and H2, without opening a network port. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK,
        properties = {"logging.level.io.github.parkwoong.gateway.filter.HistoryLogger=ERROR",
                "spring.datasource.url=jdbc:h2:mem:benchmark;DB_CLOSE_DELAY=-1;DB_CLOSE_ON_EXIT=FALSE"})
class WebFilterBenchmark {
    @Autowired ApplicationContext context;
    @Autowired HistoryLogger logger;
    @Autowired HistoryRepository repository;
    @Autowired BenchmarkMetrics metrics;

    @Test
    void compareModes() throws Exception {
        int requests = Integer.getInteger("benchmark.requests", 300);
        int warmup = Integer.getInteger("benchmark.warmup", 60);
        int concurrency = Integer.getInteger("benchmark.concurrency", 32);
        int repeats = Integer.getInteger("benchmark.repeats", 3);
        int delayMs = Integer.getInteger("benchmark.delay", 20);
        int bodyBytes = Integer.getInteger("benchmark.bodyBytes", 512);

        WebTestClient client = WebTestClient.bindToApplicationContext(context)
                .configureClient().responseTimeout(Duration.ofSeconds(30)).build();
        byte[] body = new byte[bodyBytes];
        Arrays.fill(body, (byte) 'x');
        ExecutorService pool = Executors.newFixedThreadPool(concurrency);
        List<Map<String, Object>> results = new ArrayList<>();
        try {
            for (int round = 1; round <= repeats; round++) {
                List<String> modes = new ArrayList<>(Arrays.asList("off", "capture", "sync", "async"));
                if (round % 2 == 0) java.util.Collections.reverse(modes);
                for (String mode : modes) {
                    repository.deleteAll();
                    ReflectionTestUtils.setField(logger, "loggingMode", mode);
                    ReflectionTestUtils.setField(logger, "dbDelayMs", (long) delayMs);

                    long beforeWarmup = metrics.snapshot().get("saved");
                    runBatch(pool, client, body, warmup);
                    waitForSaved(mode, beforeWarmup + warmup, 30);
                    repository.deleteAll();
                    long beforeSaved = metrics.snapshot().get("saved");
                    long beforeFailed = metrics.snapshot().get("failed");

                    long start = System.nanoTime();
                    List<Result> samples = runBatch(pool, client, body, requests);
                    double elapsedSeconds = (System.nanoTime() - start) / 1_000_000_000.0;
                    long savedAtResponse = metrics.snapshot().get("saved") - beforeSaved;
                    long drainStart = System.nanoTime();
                    waitForSaved(mode, beforeSaved + requests, 30);
                    double drainSeconds = (System.nanoTime() - drainStart) / 1_000_000_000.0;

                    List<Double> latencies = new ArrayList<>();
                    Set<String> sentTransactionIds = new HashSet<>();
                    int exact = 0;
                    for (Result sample : samples) {
                        latencies.add(sample.ms);
                        sentTransactionIds.add(sample.transactionId);
                        if (sample.exact) exact++;
                    }
                    latencies.sort(Double::compareTo);
                    Set<String> recordedTransactionIds = new HashSet<>();
                    final int[] status200 = {0};
                    repository.findAll().forEach(history -> {
                        recordedTransactionIds.add(history.getTransactionId());
                        if ("200".equals(history.getResponseStatus())) status200[0]++;
                    });
                    recordedTransactionIds.retainAll(sentTransactionIds);

                    Map<String, Object> result = new LinkedHashMap<>();
                    result.put("mode", mode);
                    result.put("round", round);
                    result.put("dbDelayMs", delayMs);
                    result.put("bodyBytes", bodyBytes);
                    result.put("requests", requests);
                    result.put("concurrency", concurrency);
                    result.put("rps", requests / elapsedSeconds);
                    result.put("p50Ms", percentile(latencies, .5));
                    result.put("p95Ms", percentile(latencies, .95));
                    result.put("p99Ms", percentile(latencies, .99));
                    result.put("bodyExact", exact);
                    result.put("transactionIdsMatched", recordedTransactionIds.size());
                    result.put("status200", status200[0]);
                    result.put("savedAtResponse", savedAtResponse);
                    result.put("savedAfterDrain", metrics.snapshot().get("saved") - beforeSaved);
                    result.put("failed", metrics.snapshot().get("failed") - beforeFailed);
                    result.put("drainSeconds", drainSeconds);
                    results.add(result);
                    System.out.println("BENCHMARK " + new ObjectMapper().writeValueAsString(result));
                    assertEquals(requests, exact, "HTTP response body changed");
                    assertEquals(mode.equals("sync") || mode.equals("async") ? requests : 0,
                            recordedTransactionIds.size(), "Stored transaction IDs do not match requests");
                    assertEquals(0, metrics.snapshot().get("failed") - beforeFailed);
                }
            }
        } finally {
            pool.shutdownNow();
            pool.awaitTermination(5, TimeUnit.SECONDS);
        }
        Files.createDirectories(Paths.get("target"));
        new ObjectMapper().writerWithDefaultPrettyPrinter().writeValue(
                Paths.get("target/benchmark-inprocess.json").toFile(), results);
    }

    private List<Result> runBatch(ExecutorService pool, WebTestClient client, byte[] body, int count)
            throws Exception {
        List<Callable<Result>> jobs = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            jobs.add(() -> {
                String transactionId = "bench-" + UUID.randomUUID();
                long start = System.nanoTime();
                byte[] received = client.post().uri("/sample")
                        .header("transaction_id", transactionId).header("Content-Type", "text/plain")
                        .bodyValue(body).exchange().expectStatus().isOk()
                        .expectBody().returnResult().getResponseBody();
                return new Result(transactionId, (System.nanoTime() - start) / 1_000_000.0,
                        Arrays.equals(body, received));
            });
        }
        List<Future<Result>> futures = pool.invokeAll(jobs);
        List<Result> results = new ArrayList<>();
        for (Future<Result> future : futures) results.add(future.get());
        return results;
    }

    private void waitForSaved(String mode, long expected, int seconds) throws Exception {
        if (!mode.equals("sync") && !mode.equals("async")) return;
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(seconds);
        while (metrics.snapshot().get("saved") < expected) {
            if (System.nanoTime() >= deadline) {
                throw new AssertionError("Timed out waiting for saved logs: " + metrics.snapshot());
            }
            Thread.sleep(10);
        }
    }

    private static double percentile(List<Double> sorted, double fraction) {
        return sorted.get((int) Math.floor((sorted.size() - 1) * fraction));
    }

    private static class Result {
        final String transactionId;
        final double ms;
        final boolean exact;
        Result(String transactionId, double ms, boolean exact) {
            this.transactionId = transactionId;
            this.ms = ms;
            this.exact = exact;
        }
    }
}
