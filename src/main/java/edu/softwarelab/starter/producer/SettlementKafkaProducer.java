package edu.softwarelab.starter.producer;

import edu.softwarelab.starter.dto.ExecuteExternalTransferResult;
import edu.softwarelab.starter.kafka.KafkaTopics;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.SendResult;
import org.springframework.stereotype.Component;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import java.util.concurrent.CompletableFuture;

@Component
public class SettlementKafkaProducer {

    private static final Logger log = LoggerFactory.getLogger(SettlementKafkaProducer.class);
    private final KafkaTemplate<String, Object> kafkaTemplate;

    public SettlementKafkaProducer(@Qualifier("s3KafkaTemplate") KafkaTemplate<String, Object> kafkaTemplate) {
        this.kafkaTemplate = kafkaTemplate;
    }

    // ارسال پاسخ انتقال وجه به S3 (کلید پیام: transaction_id)
    public CompletableFuture<SendResult<String, Object>> sendTransferResult(ExecuteExternalTransferResult result) {
        log.info("Sending ExecuteExternalTransferResult for transactionId: {}", result.getTransactionId());
        // ارسال پاسخ به تاپیک نتیجه عملیات
        CompletableFuture<SendResult<String, Object>> send =
                kafkaTemplate.send(KafkaTopics.EVT_OPERATION_RESULT, result.getTransactionId().toString(), result);
        System.out.println("Sending ExecuteExternalTransferResult for transactionId: " + result.getTransactionId());
        return send;
    }
}
