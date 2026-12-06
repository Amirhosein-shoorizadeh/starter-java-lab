package edu.softwarelab.starter.health;

/**
 * قرارداد بررسی غیرتغییردهنده‌ی آمادگی هر وابستگی خارجی سرویس.
 */
public interface DependencyProbe {

    DependencyHealth check();
}
