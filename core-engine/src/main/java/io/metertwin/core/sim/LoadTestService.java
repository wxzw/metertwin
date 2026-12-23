package io.metertwin.core.sim;

import org.springframework.stereotype.Service;

import java.util.Arrays;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * High-concurrency load test mode toggle and lock-free rolling throughput/latency metrics.
 */
@Service
public class LoadTestService {

    private static final int LATENCY_WINDOW = 256;
    private static final int TPS_BUCKETS = 5;

    private final AtomicBoolean enabled = new AtomicBoolean(false);
    private final AtomicLong totalRequests = new AtomicLong(0);
    private final AtomicLong totalResponses = new AtomicLong(0);
    private final AtomicLong errorCount = new AtomicLong(0);
    private final AtomicLong startedAtMs = new AtomicLong(System.currentTimeMillis());

    private final long[] latenciesMs = new long[LATENCY_WINDOW];
    private final AtomicInteger latencyCursor = new AtomicInteger(0);

    private final long[] bucketSec = new long[TPS_BUCKETS];
    private final AtomicLong[] bucketCount = new AtomicLong[TPS_BUCKETS];

    public LoadTestService() {
        for (int i = 0; i < TPS_BUCKETS; i++) {
            bucketCount[i] = new AtomicLong(0);
        }
    }

    public record LoadTestMetrics(
            boolean enabled,
            long totalRequests,
            long totalResponses,
            long errorCount,
            double tps,
            double avgLatencyMs,
            double p95LatencyMs,
            int onlineMeters,
            int totalMeters,
            long uptimeSec
    ) {}

    public boolean isEnabled() {
        return enabled.get();
    }

    public void setEnabled(boolean value) {
        boolean prev = enabled.getAndSet(value);
        if (!prev && value) {
            startedAtMs.set(System.currentTimeMillis());
        }
    }

    public void recordExchange(long latencyMs, boolean replied, boolean error) {
        totalRequests.incrementAndGet();
        if (replied) totalResponses.incrementAndGet();
        if (error) errorCount.incrementAndGet();

        int idx = Math.floorMod(latencyCursor.getAndIncrement(), LATENCY_WINDOW);
        latenciesMs[idx] = Math.max(0L, latencyMs);

        long nowSec = System.currentTimeMillis() / 1000L;
        int bIdx = (int) (nowSec % TPS_BUCKETS);
        synchronized (bucketSec) {
            if (bucketSec[bIdx] != nowSec) {
                bucketSec[bIdx] = nowSec;
                bucketCount[bIdx].set(0);
            }
            bucketCount[bIdx].incrementAndGet();
        }
    }

    public void reset() {
        totalRequests.set(0);
        totalResponses.set(0);
        errorCount.set(0);
        latencyCursor.set(0);
        Arrays.fill(latenciesMs, 0L);
        synchronized (bucketSec) {
            Arrays.fill(bucketSec, 0L);
            for (AtomicLong c : bucketCount) c.set(0);
        }
        startedAtMs.set(System.currentTimeMillis());
    }

    public LoadTestMetrics snapshot(int onlineMeters, int totalMeters) {
        long nowSec = System.currentTimeMillis() / 1000L;
        long recentSum = 0;
        synchronized (bucketSec) {
            for (int i = 0; i < TPS_BUCKETS; i++) {
                if (nowSec - bucketSec[i] < TPS_BUCKETS) {
                    recentSum += bucketCount[i].get();
                }
            }
        }
        double tps = Math.round((recentSum / (double) TPS_BUCKETS) * 10.0) / 10.0;

        int filled = Math.min(LATENCY_WINDOW, latencyCursor.get());
        double avg = 0.0;
        double p95 = 0.0;
        if (filled > 0) {
            long[] copy = new long[filled];
            System.arraycopy(latenciesMs, 0, copy, 0, filled);
            Arrays.sort(copy);
            long sum = 0;
            for (long v : copy) sum += v;
            avg = Math.round((sum / (double) filled) * 10.0) / 10.0;
            int p95Idx = Math.min(filled - 1, (int) Math.ceil(filled * 0.95) - 1);
            p95 = copy[Math.max(0, p95Idx)];
        }

        long uptimeSec = Math.max(0L, (System.currentTimeMillis() - startedAtMs.get()) / 1000L);
        return new LoadTestMetrics(
                enabled.get(),
                totalRequests.get(),
                totalResponses.get(),
                errorCount.get(),
                tps,
                avg,
                p95,
                onlineMeters,
                totalMeters,
                uptimeSec
        );
    }
}
