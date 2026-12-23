package io.metertwin.core.sim;

import org.springframework.stereotype.Service;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.temporal.TemporalAdjusters;

/**
 * Global Virtual Grid Clock supporting speed multiplication (1x..3600x), pause,
 * and one-click time-travel jumps (before midnight, before month-end, TOU peak).
 */
@Service
public class VirtualClockService {

    private static final ZoneId ZONE = ZoneId.systemDefault();
    private static final DateTimeFormatter ISO_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss").withZone(ZONE);

    private static volatile long anchorRealMs = System.currentTimeMillis();
    private static volatile long anchorVirtualMs = anchorRealMs;
    private static volatile double speedMultiplier = 1.0;
    private static volatile boolean paused = false;

    public record ClockState(
            long virtualNowMs,
            String virtualTimeIso,
            double speedMultiplier,
            boolean paused,
            long offsetFromRealSec
    ) {}

    public static Instant currentNow() {
        long realNow = System.currentTimeMillis();
        if (paused) {
            return Instant.ofEpochMilli(anchorVirtualMs);
        }
        long elapsedReal = Math.max(0L, realNow - anchorRealMs);
        long virtualMs = anchorVirtualMs + Math.round(elapsedReal * speedMultiplier);
        return Instant.ofEpochMilli(virtualMs);
    }

    public static synchronized void resetToSystemNow() {
        long now = System.currentTimeMillis();
        anchorRealMs = now;
        anchorVirtualMs = now;
        speedMultiplier = 1.0;
        paused = false;
    }

    public synchronized ClockState snapshot() {
        Instant vNow = currentNow();
        long realSec = System.currentTimeMillis() / 1000L;
        return new ClockState(
                vNow.toEpochMilli(),
                ISO_FMT.format(vNow),
                speedMultiplier,
                paused,
                vNow.getEpochSecond() - realSec
        );
    }

    public synchronized ClockState configure(Double newSpeed, Boolean newPaused, Long offsetFromRealSec) {
        long realNow = System.currentTimeMillis();
        long curVirtual = currentNow().toEpochMilli();
        anchorRealMs = realNow;
        if (offsetFromRealSec != null) {
            anchorVirtualMs = realNow + offsetFromRealSec * 1000L;
        } else {
            anchorVirtualMs = curVirtual;
        }
        if (newSpeed != null) {
            speedMultiplier = Math.max(0.1, Math.min(86400.0, newSpeed));
        }
        if (newPaused != null) {
            paused = newPaused;
        }
        return snapshot();
    }

    public synchronized ClockState jump(String preset) {
        if (preset == null || preset.isBlank()) {
            return snapshot();
        }
        long realNow = System.currentTimeMillis();
        Instant cur = currentNow();
        LocalDateTime ldt = LocalDateTime.ofInstant(cur, ZONE);
        String key = preset.trim().toUpperCase();

        switch (key) {
            case "RESET_NOW" -> {
                resetToSystemNow();
                return snapshot();
            }
            case "BEFORE_MIDNIGHT" -> {
                LocalDateTime target = LocalDateTime.of(ldt.toLocalDate(), LocalTime.of(23, 59, 50));
                if (!target.isAfter(ldt)) {
                    target = target.plusDays(1);
                }
                anchorRealMs = realNow;
                anchorVirtualMs = target.atZone(ZONE).toInstant().toEpochMilli();
            }
            case "BEFORE_MONTH_END" -> {
                LocalDate lastDay = ldt.toLocalDate().with(TemporalAdjusters.lastDayOfMonth());
                LocalDateTime target = LocalDateTime.of(lastDay, LocalTime.of(23, 59, 50));
                if (!target.isAfter(ldt)) {
                    LocalDate nextMonthLast = ldt.toLocalDate().plusMonths(1).with(TemporalAdjusters.lastDayOfMonth());
                    target = LocalDateTime.of(nextMonthLast, LocalTime.of(23, 59, 50));
                }
                anchorRealMs = realNow;
                anchorVirtualMs = target.atZone(ZONE).toInstant().toEpochMilli();
            }
            case "TOU_PEAK" -> {
                LocalDateTime target = LocalDateTime.of(ldt.toLocalDate(), LocalTime.of(19, 59, 50));
                if (!target.isAfter(ldt)) {
                    target = target.plusDays(1);
                }
                anchorRealMs = realNow;
                anchorVirtualMs = target.atZone(ZONE).toInstant().toEpochMilli();
            }
            case "PLUS_1H", "+1H" -> {
                anchorRealMs = realNow;
                anchorVirtualMs = cur.plusSeconds(3600L).toEpochMilli();
            }
            case "PLUS_1D", "+1D" -> {
                anchorRealMs = realNow;
                anchorVirtualMs = cur.plusSeconds(86400L).toEpochMilli();
            }
            case "PLUS_30D", "+30D" -> {
                anchorRealMs = realNow;
                anchorVirtualMs = cur.plusSeconds(30L * 86400L).toEpochMilli();
            }
            default -> {
                return snapshot();
            }
        }
        return snapshot();
    }
}
