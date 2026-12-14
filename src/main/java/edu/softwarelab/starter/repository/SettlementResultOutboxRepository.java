package edu.softwarelab.starter.repository;

import edu.softwarelab.starter.entity.SettlementResultOutbox;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.UUID;

public interface SettlementResultOutboxRepository extends JpaRepository<SettlementResultOutbox, UUID> {
    long countByTransferId(UUID transferId);
    long countByStatus(String status);
}
