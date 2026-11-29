package io.github.parkwoong.gateway.benchmark;

import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

@Component
public class BenchmarkMetrics {
    private final AtomicLong submitted = new AtomicLong();
    private final AtomicLong saved = new AtomicLong();
    private final AtomicLong failed = new AtomicLong();

    public void submitted() { submitted.incrementAndGet(); }
    public void saved() { saved.incrementAndGet(); }
    public void failed() { failed.incrementAndGet(); }

    public Map<String, Long> snapshot() {
        Map<String, Long> result = new LinkedHashMap<>();
        result.put("submitted", submitted.get());
        result.put("saved", saved.get());
        result.put("failed", failed.get());
        return result;
    }
}
