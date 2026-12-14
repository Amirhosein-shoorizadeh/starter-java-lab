package edu.softwarelab.starter.entity;

/** نوع تسویه. RTGS/SATNA = پردازش لحظه‌ای، ACH/PAYA = دسته‌ای پایا. */
public final class SettlementType {
    public static final String RTGS = "RTGS";
    public static final String SATNA = "SATNA";
    public static final String PAYA = "PAYA";
    public static final String ACH = "ACH";

    private SettlementType() {
    }

    public static boolean isImmediateRtgs(String type) {
        return RTGS.equals(type) || SATNA.equals(type);
    }

    public static boolean isBatchPaya(String type) {
        return ACH.equals(type) || PAYA.equals(type);
    }
}
