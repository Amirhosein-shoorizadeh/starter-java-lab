package edu.softwarelab.starter.health;

import org.apache.kafka.clients.admin.AdminClient;
import org.apache.kafka.clients.admin.AdminClientConfig;
import org.apache.kafka.clients.admin.DescribeClusterOptions;
import org.apache.kafka.common.Node;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;

/**
 * بررسی آمادگی خوشه(های) Kafka با خواندن متادیتای کلاستر و بدون ارسال پیام آزمایشی به تاپیک‌ها.
 */
@Component
public class KafkaReadinessProbe implements DependencyProbe {

    private static final Logger log = LoggerFactory.getLogger(KafkaReadinessProbe.class);
    public static final String DEPENDENCY_NAME = "kafka";

    private final Map<String, String> clusterTargets;
    private final int timeoutMs;
    private final Function<Map<String, Object>, AdminClient> adminClientFactory;

    @Autowired
    public KafkaReadinessProbe(
            @Value("${kafka.clusters.s3.bootstrap-servers:localhost:9092}") String s3BootstrapServers,
            @Value("${kafka.clusters.s6.bootstrap-servers:localhost:9092}") String s6BootstrapServers,
            @Value("${readiness.kafka.timeout-ms:2000}") int timeoutMs) {
        this(buildTargets(s3BootstrapServers, s6BootstrapServers), timeoutMs, AdminClient::create);
    }

    KafkaReadinessProbe(
            Map<String, String> clusterTargets,
            int timeoutMs,
            Function<Map<String, Object>, AdminClient> adminClientFactory) {
        this.clusterTargets = new LinkedHashMap<>(clusterTargets);
        this.timeoutMs = timeoutMs;
        this.adminClientFactory = adminClientFactory;
    }

    @Override
    public DependencyHealth check() {
        if (clusterTargets.isEmpty()) {
            log.warn("Kafka readiness check failed: no Kafka bootstrap servers configured");
            return DependencyHealth.down(DEPENDENCY_NAME, "No Kafka bootstrap servers configured.");
        }

        Map<String, String> checkedBootstraps = new LinkedHashMap<>();
        for (Map.Entry<String, String> entry : clusterTargets.entrySet()) {
            String clusterName = entry.getKey();
            String bootstrap = entry.getValue();

            String previousOutcome = checkedBootstraps.get(bootstrap);
            if (previousOutcome != null) {
                if (!"UP".equals(previousOutcome)) {
                    return DependencyHealth.down(DEPENDENCY_NAME, previousOutcome);
                }
                continue;
            }

            String failure = probeCluster(clusterName, bootstrap);
            if (failure != null) {
                checkedBootstraps.put(bootstrap, failure);
                return DependencyHealth.down(DEPENDENCY_NAME, failure);
            }
            checkedBootstraps.put(bootstrap, "UP");
        }

        log.debug("Kafka readiness check succeeded for clusters={}", clusterTargets.keySet());
        return DependencyHealth.up(DEPENDENCY_NAME);
    }

    private String probeCluster(String clusterName, String bootstrapServers) {
        Map<String, Object> config = new LinkedHashMap<>();
        config.put(AdminClientConfig.BOOTSTRAP_SERVERS_CONFIG, bootstrapServers);
        config.put(AdminClientConfig.REQUEST_TIMEOUT_MS_CONFIG, timeoutMs);
        config.put(AdminClientConfig.DEFAULT_API_TIMEOUT_MS_CONFIG, timeoutMs);
        config.put(AdminClientConfig.SOCKET_CONNECTION_SETUP_TIMEOUT_MS_CONFIG, Math.min(timeoutMs, 1500));
        config.put(AdminClientConfig.SOCKET_CONNECTION_SETUP_TIMEOUT_MAX_MS_CONFIG, timeoutMs);
        config.put(AdminClientConfig.RETRIES_CONFIG, 0);

        AdminClient client = null;
        try {
            client = adminClientFactory.apply(config);
            Collection<Node> nodes = client.describeCluster(new DescribeClusterOptions().timeoutMs(timeoutMs))
                    .nodes()
                    .get(timeoutMs, TimeUnit.MILLISECONDS);
            if (nodes == null || nodes.isEmpty()) {
                log.warn("Kafka readiness check failed for cluster={} ({}): no active broker nodes",
                        clusterName, bootstrapServers);
                return "Kafka cluster '" + clusterName + "' reported no active broker nodes.";
            }
            return null;
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            log.warn("Kafka readiness check interrupted for cluster={} ({})", clusterName, bootstrapServers, ex);
            return "Kafka readiness check interrupted for cluster '" + clusterName + "'.";
        } catch (Exception ex) {
            String message = ex.getCause() != null ? ex.getCause().getMessage() : ex.getMessage();
            log.warn("Kafka readiness check failed for cluster={} ({}): {}", clusterName, bootstrapServers, message);
            return "Failed to reach Kafka cluster '" + clusterName + "': " + message;
        } finally {
            if (client != null) {
                try {
                    client.close(Duration.ofMillis(500));
                } catch (Exception closeEx) {
                    log.debug("Ignoring error while closing Kafka AdminClient: {}", closeEx.getMessage());
                }
            }
        }
    }

    private static Map<String, String> buildTargets(String s3Bootstrap, String s6Bootstrap) {
        Map<String, String> targets = new LinkedHashMap<>();
        if (s3Bootstrap != null && !s3Bootstrap.isBlank()) {
            targets.put("s3", s3Bootstrap.trim());
        }
        if (s6Bootstrap != null && !s6Bootstrap.isBlank()) {
            targets.put("s6", s6Bootstrap.trim());
        }
        return targets;
    }
}
