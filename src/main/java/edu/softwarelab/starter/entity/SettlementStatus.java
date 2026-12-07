package edu.softwarelab.starter.entity;

import java.util.Set;

/** وضعیت‌های مجاز تراکنش تسویه (باید با constraint در migration یکی باشد). */
public final class SettlementStatus {
    public static final String PENDING = "PENDING";
    public static final String ACCEPTED = "ACCEPTED";
    public static final String PROCESSING = "PROCESSING";
    public static final String SETTLED = "SETTLED";
    public static final String FAILED = "FAILED";
    public static final String SETTLED_CONFIRMED = "SETTLED_CONFIRMED";

    private static final Set<String> IN_PROGRESS_STATUSES = Set.of(PENDING, ACCEPTED, PROCESSING);
    private static final Set<String> FINALIZED_STATUSES = Set.of(SETTLED, FAILED, SETTLED_CONFIRMED);

    private SettlementStatus() {
    }

    public static boolean isInProgress(String status) {
        return status != null && IN_PROGRESS_STATUSES.contains(status);
    }

    public static boolean isFinalized(String status) {
        return status != null && FINALIZED_STATUSES.contains(status);
    }

    public static boolean isReadyForProcessing(String status) {
        return PENDING.equals(status) || ACCEPTED.equals(status);
    }
}
