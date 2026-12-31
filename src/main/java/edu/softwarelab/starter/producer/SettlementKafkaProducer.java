package edu.softwarelab.starter.producer;

import edu.softwarelab.starter.dto.ExecuteExternalTransferResult;
import edu.softwarelab.starter.dto.InquireExternalTransferResult;
import edu.softwarelab.starter.kafka.KafkaTopics;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.SendResult;
import org.springframework.stereotype.Component;

import java.util.concurrent.CompletableFuture;

@Component
public class SettlementKafkaProducer {

    private static final Logger log = LoggerFactory.getLogger(SettlementKafkaProducer.class);
    private final KafkaTemplate<String, Object> kafkaTemplate;

    public SettlementKafkaProducer(@Qualifier("s3KafkaTemplate") KafkaTemplate<String, Object> kafkaTemplate) {
        this.kafkaTemplate = kafkaTemplate;
    }

    /** ارسال پاسخ انتقال وجه یا رد دستور به S3 (کلید پیام: transaction_id). */
    public CompletableFuture<SendResult<String, Object>> sendTransferResult(ExecuteExternalTransferResult result) {
        log.info("Sending ExecuteExternalTransferResult for transaction_id={}, outcome={}",
                result.getTransactionId(), result.getOutcome());
        return kafkaTemplate.send(KafkaTopics.EVT_OPERATION_RESULT, result.getTransactionId().toString(), result);
    }

    /** ارسال پاسخ استعلام انتقال وجه به S3 (کلید پیام: transaction_id). */
    public CompletableFuture<SendResult<String, Object>> sendInquireResult(InquireExternalTransferResult result) {
        log.info("Sending InquireExternalTransferResult for transaction_id={}, outcome={}",
                result.getTransactionId(), result.getOutcome());
        return kafkaTemplate.send(KafkaTopics.EVT_OPERATION_RESULT, result.getTransactionId().toString(), result);
    }
}
