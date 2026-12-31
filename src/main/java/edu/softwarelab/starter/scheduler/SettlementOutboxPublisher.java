package edu.softwarelab.starter.scheduler;

import com.fasterxml.jackson.databind.ObjectMapper;
import edu.softwarelab.starter.dto.ExecuteExternalTransferResult;
import edu.softwarelab.starter.producer.SettlementKafkaProducer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/** Delivers committed outbox rows after releasing all database locks. */
@Component
@ConditionalOnProperty(name = "settlement.outbox.publisher-enabled", havingValue = "true", matchIfMissing = true)
public class SettlementOutboxPublisher {

    private static final Logger log = LoggerFactory.getLogger(SettlementOutboxPublisher.class);
    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;
    private final SettlementKafkaProducer producer;
    private final TransactionTemplate transaction;
    private final int batchSize;

    public SettlementOutboxPublisher(JdbcTemplate jdbc, ObjectMapper mapper,
                                     SettlementKafkaProducer producer,
                                     PlatformTransactionManager transactionManager,
                                     @Value("${settlement.outbox.batch-size:50}") int batchSize) {
        this.jdbc = jdbc;
        this.mapper = mapper;
        this.producer = producer;
        this.batchSize = batchSize;
        this.transaction = new TransactionTemplate(transactionManager);
        this.transaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    @Scheduled(fixedDelayString = "${settlement.outbox.poll-ms:1000}")
    public void publishPending() {
        List<Delivery> batch = transaction.execute(status -> claimBatch());
        if (batch == null || batch.isEmpty()) return;
        for (int i = 0; i < batch.size(); i++) {
            if (!deliver(batch.get(i))) {
                // با اولین خطای Kafka بقیه‌ی دسته را رها می‌کنیم تا نخ معطل نماند.
                releaseRemaining(batch.subList(i + 1, batch.size()));
                break;
            }
        }
    }

    private List<Delivery> claimBatch() {
        OffsetDateTime now = OffsetDateTime.now();
        return jdbc.query("""
                WITH picked AS (
                    SELECT id FROM settlement_result_outbox
                    WHERE status = 'PENDING'
                       OR (status = 'PROCESSING' AND processing_started_at < ?)
                    ORDER BY created_at, id
                    LIMIT ? FOR UPDATE SKIP LOCKED
                )
                UPDATE settlement_result_outbox AS outbox
                   SET status = 'PROCESSING', processing_started_at = ?,
                       attempt_count = outbox.attempt_count + 1
                  FROM picked
                 WHERE outbox.id = picked.id
                RETURNING outbox.id, outbox.payload
                """, (rs, rowNum) -> new Delivery(rs.getObject(1, UUID.class), rs.getString(2)),
                now.minusSeconds(60), batchSize, now);
    }

    private boolean deliver(Delivery delivery) {
        try {
            ExecuteExternalTransferResult result = mapper.readValue(delivery.payload(), ExecuteExternalTransferResult.class);
            producer.sendTransferResult(result).get(10, TimeUnit.SECONDS);
            transaction.executeWithoutResult(status -> jdbc.update("""
                    UPDATE settlement_result_outbox
                       SET status = 'DELIVERED', delivered_at = ?, processing_started_at = NULL, last_error = NULL
                     WHERE id = ? AND status = 'PROCESSING'
                    """, OffsetDateTime.now(), delivery.id()));
            return true;
        } catch (Exception exception) {
            if (exception instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            String message = exception.getMessage() == null ? exception.getClass().getSimpleName() : exception.getMessage();
            if (message.length() > 500) message = message.substring(0, 500);
            String finalMessage = message;
            transaction.executeWithoutResult(status -> jdbc.update("""
                    UPDATE settlement_result_outbox
                       SET status = 'PENDING', processing_started_at = NULL, last_error = ?
                     WHERE id = ? AND status = 'PROCESSING'
                    """, finalMessage, delivery.id()));
            log.warn("Could not deliver settlement result outbox id={}; aborting batch for retry", delivery.id(), exception);
            return false;
        }
    }

    private void releaseRemaining(List<Delivery> remaining) {
        if (remaining.isEmpty()) return;
        transaction.executeWithoutResult(status -> {
            for (Delivery d : remaining) {
                jdbc.update("""
                        UPDATE settlement_result_outbox
                           SET status = 'PENDING', processing_started_at = NULL
                         WHERE id = ? AND status = 'PROCESSING'
                        """, d.id());
            }
        });
    }

    private record Delivery(UUID id, String payload) { }
}
