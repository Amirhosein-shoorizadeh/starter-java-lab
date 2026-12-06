package edu.softwarelab.starter.service;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class RtgsDispatchQueueTest {

    @Test
    @DisplayName("صف پردازش آنی فقط تراکنش‌های RTGS و SATNA را ثبت می‌کند و ACH/PAYA را رد می‌کند")
    void enqueuesImmediateTypesAndIgnoresBatchTypes() {
        RtgsDispatchQueue queue = new RtgsDispatchQueue();
        UUID rtgsId = UUID.randomUUID();
        UUID satnaId = UUID.randomUUID();
        UUID achId = UUID.randomUUID();
        UUID payaId = UUID.randomUUID();

        queue.onRtgsTransferPending(new RtgsTransferPendingEvent(rtgsId, "RTGS", "c1"));
        queue.onRtgsTransferPending(new RtgsTransferPendingEvent(satnaId, "SATNA", "c2"));
        queue.onRtgsTransferPending(new RtgsTransferPendingEvent(achId, "ACH", "c3"));
        queue.onRtgsTransferPending(new RtgsTransferPendingEvent(payaId, "PAYA", "c4"));

        assertThat(queue.size()).isEqualTo(2);
        assertThat(queue.contains(rtgsId)).isTrue();
        assertThat(queue.contains(satnaId)).isTrue();
        assertThat(queue.contains(achId)).isFalse();
        assertThat(queue.contains(payaId)).isFalse();
        assertThat(queue.pollNext()).isEqualTo(rtgsId);
        assertThat(queue.pollNext()).isEqualTo(satnaId);
        assertThat(queue.pollNext()).isNull();
    }
}
