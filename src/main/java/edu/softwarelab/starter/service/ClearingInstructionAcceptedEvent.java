package edu.softwarelab.starter.service;

import java.util.UUID;

/** رویداد داخلی بعد از commit برای پردازش ناهمگام دستور تسویه. */
public record ClearingInstructionAcceptedEvent(UUID transferId, String correlationId) {
}
