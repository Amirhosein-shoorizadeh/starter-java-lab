package edu.softwarelab.starter.health;

/**
 * وضعیت آمادگی یک وابستگی ضروری سرویس (مثل پایگاه داده یا Kafka).
 */
public record DependencyHealth(String name, boolean up, String detail) {

    public static DependencyHealth up(String name) {
        return new DependencyHealth(name, true, "UP");
    }

    public static DependencyHealth down(String name, String detail) {
        return new DependencyHealth(name, false, detail != null && !detail.isBlank() ? detail : "Unavailable");
    }

    public String statusText() {
        return up ? "UP" : "DOWN";
    }
}
