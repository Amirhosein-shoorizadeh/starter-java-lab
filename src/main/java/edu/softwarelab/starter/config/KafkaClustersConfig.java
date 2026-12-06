package edu.softwarelab.starter.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import edu.softwarelab.starter.consumer.InvalidTransferErrorHandler;
import edu.softwarelab.starter.exception.ValidationException;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.apache.kafka.common.serialization.StringSerializer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.ConcurrentKafkaListenerContainerFactory;
import org.springframework.kafka.core.DefaultKafkaConsumerFactory;
import org.springframework.kafka.core.DefaultKafkaProducerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.core.ProducerFactory;
import org.springframework.kafka.listener.ConsumerRecordRecoverer;
import org.springframework.kafka.listener.ContainerProperties;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.kafka.support.converter.StringJsonMessageConverter;
import org.springframework.kafka.support.serializer.DeserializationException;
import org.springframework.kafka.support.serializer.JsonSerializer;
import org.springframework.messaging.converter.MessageConversionException;
import org.springframework.util.backoff.FixedBackOff;

import java.util.HashMap;
import java.util.Map;

/**
 * تنظیمات Kafka برای دو cluster: S3 (دستور انتقال و نتیجه) و S6 (گزارش روزانه).
 * Producer برای S6 در S6KafkaConfig از قبل هست.
 * Consumerها رشته می‌خوانند و StringJsonMessageConverter بر اساس نوع پارامتر متد @KafkaListener
 * به DTO تبدیل می‌کند؛ پس برای هر listener یک factory کافی است.
 */
@Configuration
public class KafkaClustersConfig {

    private static final Logger log = LoggerFactory.getLogger(KafkaClustersConfig.class);

    @Value("${kafka.clusters.s3.bootstrap-servers:localhost:9092}")
    private String s3Bootstrap;

    @Value("${kafka.clusters.s6.bootstrap-servers:localhost:9092}")
    private String s6Bootstrap;

    /** در تست‌ها false می‌شود تا listenerها به broker وصل نشوند. */
    @Value("${kafka.listeners.auto-startup:true}")
    private boolean autoStartup;

    @Bean(name = "s3KafkaTemplate")
    public KafkaTemplate<String, Object> s3KafkaTemplate(ObjectMapper objectMapper) {
        return new KafkaTemplate<>(producerFactory(s3Bootstrap, objectMapper));
    }

    @Bean(name = "s3ListenerFactory")
    public ConcurrentKafkaListenerContainerFactory<String, String> s3ListenerFactory(
            ObjectMapper objectMapper,
            InvalidTransferErrorHandler invalidTransferErrorHandler) {
        ConcurrentKafkaListenerContainerFactory<String, String> factory =
                listenerFactory(s3Bootstrap, objectMapper);
        factory.getContainerProperties().setAckMode(ContainerProperties.AckMode.MANUAL_IMMEDIATE);
        factory.setCommonErrorHandler(createS3ErrorHandler(invalidTransferErrorHandler));
        return factory;
    }

    public static DefaultErrorHandler createS3ErrorHandler(InvalidTransferErrorHandler invalidTransferErrorHandler) {
        ConsumerRecordRecoverer recoverer = (record, ex) -> {
            if (InvalidTransferErrorHandler.isValidationOrConversionFailure(ex)) {
                invalidTransferErrorHandler.handleUnreadableRecord(record, ex);
                return;
            }
            log.error("Kafka transfer persistence failed; preserving uncommitted offset for recovery. "
                            + "topic={}, partition={}, offset={}",
                    record != null ? record.topic() : "unknown",
                    record != null ? record.partition() : -1,
                    record != null ? record.offset() : -1L,
                    ex);
            throw new IllegalStateException("Preserving offset after transfer persistence failure", ex);
        };
        DefaultErrorHandler errorHandler = new DefaultErrorHandler(recoverer, new FixedBackOff(1000L, 3L));
        errorHandler.addNotRetryableExceptions(
                ValidationException.class,
                IllegalArgumentException.class,
                MessageConversionException.class,
                DeserializationException.class);
        errorHandler.setAckAfterHandle(false);
        return errorHandler;
    }

    @Bean(name = "s6ListenerFactory")
    public ConcurrentKafkaListenerContainerFactory<String, String> s6ListenerFactory(ObjectMapper objectMapper) {
        return listenerFactory(s6Bootstrap, objectMapper);
    }

    private ProducerFactory<String, Object> producerFactory(String bootstrap, ObjectMapper objectMapper) {
        Map<String, Object> config = new HashMap<>();
        config.put(ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, bootstrap);
        config.put(ProducerConfig.ACKS_CONFIG, "all");
        config.put(ProducerConfig.ENABLE_IDEMPOTENCE_CONFIG, true);
        JsonSerializer<Object> valueSerializer = new JsonSerializer<>(objectMapper);
        valueSerializer.setAddTypeInfo(false);
        return new DefaultKafkaProducerFactory<>(config, new StringSerializer(), valueSerializer);
    }

    private ConcurrentKafkaListenerContainerFactory<String, String> listenerFactory(
            String bootstrap, ObjectMapper objectMapper) {
        Map<String, Object> config = new HashMap<>();
        config.put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, bootstrap);
        config.put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class);
        config.put(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class);
        config.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
        config.put(ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG, false);

        ConcurrentKafkaListenerContainerFactory<String, String> factory =
                new ConcurrentKafkaListenerContainerFactory<>();
        factory.setConsumerFactory(new DefaultKafkaConsumerFactory<>(config));
        factory.setRecordMessageConverter(new StringJsonMessageConverter(objectMapper));
        // ۳ بار تلاش مجدد با فاصله‌ی ۱ ثانیه، بعد رد شدن رکورد (DLT در استوری جدا)
        factory.setCommonErrorHandler(new DefaultErrorHandler(new FixedBackOff(1000L, 3L)));
        factory.setAutoStartup(autoStartup);
        return factory;
    }
}
