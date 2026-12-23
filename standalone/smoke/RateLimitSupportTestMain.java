package jp.updateit.editroom.mcchappy.core;

import jp.updateit.editroom.mcchappy.core.dto.generated.ProtocolDtos.RateLimitSnapshot;
import jp.updateit.editroom.mcchappy.core.dto.generated.ProtocolDtos.RateLimitWindow;

public final class RateLimitSupportTestMain {
    private RateLimitSupportTestMain() {
    }

    public static void main(String[] args) {
        RateLimitWindow fiveHour = new RateLimitWindow(40, 300, 1000);
        RateLimitWindow weekly = new RateLimitWindow(73, 10080, 2000);
        RateLimitSnapshot normal = new RateLimitSnapshot(fiveHour, weekly, "plus", null);
        require(RateLimitSupport.weeklyWindow(normal) == weekly, "secondary weekly window was not selected");
        require(RateLimitSupport.remainingPercent(weekly) == 27, "remaining percentage is incorrect");

        RateLimitSnapshot weeklyPrimary = new RateLimitSnapshot(weekly, null, "pro", null);
        require(RateLimitSupport.weeklyWindow(weeklyPrimary) == weekly, "primary weekly window was not selected");

        RateLimitWindow monthly = new RateLimitWindow(10, 43200, 3000);
        require(RateLimitSupport.weeklyWindow(new RateLimitSnapshot(monthly, fiveHour, null, null)) == null,
                "non-weekly window must not be labelled as weekly");

        require(RateLimitSupport.usedPercent(new RateLimitWindow(150, 10080, 0)) == 100,
                "used percentage must be clamped to 100");
        require(RateLimitSupport.usedPercent(new RateLimitWindow(-5, 10080, 0)) == 0,
                "used percentage must be clamped to 0");
        System.out.println("RATE LIMIT SUPPORT TEST PASSED");
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
