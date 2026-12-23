package jp.updateit.editroom.mcchappy.core;

import jp.updateit.editroom.mcchappy.core.dto.generated.ProtocolDtos.RateLimitSnapshot;
import jp.updateit.editroom.mcchappy.core.dto.generated.ProtocolDtos.RateLimitWindow;

/** Utilities for selecting the weekly Codex quota window from App Server data. */
public final class RateLimitSupport {
    private static final long WEEK_MINUTES = 7L * 24L * 60L;
    private static final long MIN_WEEKLY_WINDOW_MINUTES = 6L * 24L * 60L;
    private static final long MAX_WEEKLY_WINDOW_MINUTES = 8L * 24L * 60L;
    private static final long FIVE_HOUR_MINUTES = 5L * 60L;
    private static final long MIN_FIVE_HOUR_WINDOW_MINUTES = 4L * 60L;
    private static final long MAX_FIVE_HOUR_WINDOW_MINUTES = 6L * 60L;

    private RateLimitSupport() {
    }

    public static RateLimitWindow weeklyWindow(RateLimitSnapshot snapshot) {
        return closestWindow(snapshot, WEEK_MINUTES,
                MIN_WEEKLY_WINDOW_MINUTES, MAX_WEEKLY_WINDOW_MINUTES);
    }

    /** Returns the short (about five hour) quota window, or null when App Server did not report one. */
    public static RateLimitWindow fiveHourWindow(RateLimitSnapshot snapshot) {
        return closestWindow(snapshot, FIVE_HOUR_MINUTES,
                MIN_FIVE_HOUR_WINDOW_MINUTES, MAX_FIVE_HOUR_WINDOW_MINUTES);
    }

    public static int usedPercent(RateLimitWindow window) {
        if (window == null) {
            return 0;
        }
        return (int) Math.max(0L, Math.min(100L, window.usedPercent()));
    }

    public static int remainingPercent(RateLimitWindow window) {
        return 100 - usedPercent(window);
    }

    private static RateLimitWindow closestWindow(RateLimitSnapshot snapshot, long targetMinutes,
            long minMinutes, long maxMinutes) {
        if (snapshot == null) {
            return null;
        }
        RateLimitWindow primary = candidate(snapshot.primary(), minMinutes, maxMinutes);
        RateLimitWindow secondary = candidate(snapshot.secondary(), minMinutes, maxMinutes);
        if (primary == null) {
            return secondary;
        }
        if (secondary == null) {
            return primary;
        }
        long primaryDistance = Math.abs(primary.windowDurationMins() - targetMinutes);
        long secondaryDistance = Math.abs(secondary.windowDurationMins() - targetMinutes);
        return secondaryDistance < primaryDistance ? secondary : primary;
    }

    private static RateLimitWindow candidate(RateLimitWindow window, long minMinutes, long maxMinutes) {
        if (window == null) {
            return null;
        }
        long duration = window.windowDurationMins();
        return duration >= minMinutes && duration <= maxMinutes ? window : null;
    }
}
