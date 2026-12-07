package edu.softwarelab.starter.health;

import org.apache.kafka.clients.admin.AdminClient;
import org.apache.kafka.clients.admin.DescribeClusterOptions;
import org.apache.kafka.clients.admin.DescribeClusterResult;
import org.apache.kafka.common.KafkaFuture;
import org.apache.kafka.common.Node;
import org.apache.kafka.common.errors.TimeoutException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Duration;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class DatabaseAndKafkaReadinessProbeTest {

    @Mock
    private DataSource dataSource;

    @Mock
    private Connection connection;

    @Test
    @DisplayName("پروب دیتابیس با اتصال معتبر UP برمی‌گرداند و هیچ کوئری تغییردهنده‌ای اجرا نمی‌کند")
    void databaseProbeReturnsUpWhenConnectionValidWithoutMutatingState() throws Exception {
        when(dataSource.getConnection()).thenReturn(connection);
        when(connection.isValid(2)).thenReturn(true);

        DatabaseReadinessProbe probe = new DatabaseReadinessProbe(dataSource, 2);
        DependencyHealth health = probe.check();

        assertThat(health.up()).isTrue();
        assertThat(health.name()).isEqualTo("database");
        verify(connection).isValid(2);
        verify(connection).close();
        verifyNoMoreInteractions(connection);
    }

    @Test
    @DisplayName("پروب دیتابیس در خطا یا نامعتبر بودن اتصال DOWN برمی‌گرداند")
    void databaseProbeReturnsDownOnInvalidOrSqlException() throws Exception {
        when(dataSource.getConnection()).thenReturn(connection);
        when(connection.isValid(2)).thenReturn(false);

        DatabaseReadinessProbe probe = new DatabaseReadinessProbe(dataSource, 2);
        assertThat(probe.check().up()).isFalse();

        when(dataSource.getConnection()).thenThrow(new SQLException("Connection refused"));
        DependencyHealth failed = probe.check();
        assertThat(failed.up()).isFalse();
        assertThat(failed.detail()).contains("Connection refused");
    }

    @Test
    @DisplayName("پروب Kafka متادیتای کلاستر را می‌خواند و در صورت وجود نود فعال UP برمی‌گرداند")
    void kafkaProbeReturnsUpWhenClusterHasActiveNodes() {
        AdminClient adminClient = mock(AdminClient.class);
        DescribeClusterResult clusterResult = mock(DescribeClusterResult.class);
        KafkaFuture<Collection<Node>> nodesFuture = KafkaFuture.completedFuture(List.of(new Node(1, "localhost", 9092)));
        when(adminClient.describeCluster(any(DescribeClusterOptions.class))).thenReturn(clusterResult);
        when(clusterResult.nodes()).thenReturn(nodesFuture);

        AtomicInteger createdClients = new AtomicInteger();
        KafkaReadinessProbe probe = new KafkaReadinessProbe(
                Map.of("s3", "localhost:9092", "s6", "localhost:9092"),
                1500,
                cfg -> {
                    createdClients.incrementAndGet();
                    return adminClient;
                });

        DependencyHealth health = probe.check();

        assertThat(health.up()).isTrue();
        assertThat(health.name()).isEqualTo("kafka");
        assertThat(createdClients.get()).isEqualTo(1);
        verify(adminClient, never()).createTopics(any());
        verify(adminClient).close(any(Duration.class));
    }

    @Test
    @DisplayName("پروب Kafka هنگام نبود نود فعال یا خطای اتصال DOWN برمی‌گرداند")
    void kafkaProbeReturnsDownWhenBrokerUnreachableOrEmptyNodes() {
        AdminClient emptyClient = mock(AdminClient.class);
        DescribeClusterResult emptyResult = mock(DescribeClusterResult.class);
        when(emptyClient.describeCluster(any(DescribeClusterOptions.class))).thenReturn(emptyResult);
        when(emptyResult.nodes()).thenReturn(KafkaFuture.completedFuture(Collections.emptyList()));

        KafkaReadinessProbe emptyProbe = new KafkaReadinessProbe(
                Map.of("s3", "localhost:9092"), 500, cfg -> emptyClient);
        assertThat(emptyProbe.check().up()).isFalse();

        AdminClient timeoutClient = mock(AdminClient.class);
        DescribeClusterResult timeoutResult = mock(DescribeClusterResult.class);
        org.apache.kafka.common.internals.KafkaFutureImpl<Collection<Node>> failedFuture =
                new org.apache.kafka.common.internals.KafkaFutureImpl<>();
        failedFuture.completeExceptionally(new TimeoutException("Timed out waiting for broker"));
        when(timeoutClient.describeCluster(any(DescribeClusterOptions.class))).thenReturn(timeoutResult);
        when(timeoutResult.nodes()).thenReturn(failedFuture);

        Map<String, String> distinctTargets = new LinkedHashMap<>();
        distinctTargets.put("s3", "s3-kafka:9092");
        distinctTargets.put("s6", "s6-kafka:9093");

        AdminClient healthyS3 = mock(AdminClient.class);
        DescribeClusterResult s3Result = mock(DescribeClusterResult.class);
        when(healthyS3.describeCluster(any(DescribeClusterOptions.class))).thenReturn(s3Result);
        when(s3Result.nodes()).thenReturn(KafkaFuture.completedFuture(List.of(new Node(1, "s3-kafka", 9092))));

        KafkaReadinessProbe multiClusterProbe = new KafkaReadinessProbe(
                distinctTargets,
                500,
                cfg -> "s3-kafka:9092".equals(cfg.get("bootstrap.servers")) ? healthyS3 : timeoutClient);

        DependencyHealth down = multiClusterProbe.check();
        assertThat(down.up()).isFalse();
        assertThat(down.detail()).contains("s6");
    }
}
