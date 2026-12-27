package edu.softwarelab.starter.entity;

import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.PostLoad;
import jakarta.persistence.PostPersist;
import jakarta.persistence.Transient;
import com.fasterxml.jackson.annotation.JsonIgnore;
import org.springframework.data.domain.Persistable;
import java.math.BigDecimal;

@Entity
@Table(name = "rtgs_transactions")
public class RtgsTransaction implements Persistable<String> {

    /** save() روی شیء تازه INSERT می‌کند، پس transactionId تکراری خطای یکتایی (409) می‌دهد. */
    @Transient
    private boolean isNew = true;

    @Override
    @JsonIgnore
    public boolean isNew() { return isNew; }

    @PostLoad
    @PostPersist
    void markStored() { isNew = false; }


    @Id
    private String id;

    private String sourceIban;
    private String destinationIban;
    private BigDecimal amount;
    private String description;
    private RtgsStatus status;
    private String failureReason;

    // سازنده پیش‌فرض برای JPA (الزامی)
    public RtgsTransaction() {}

    public RtgsTransaction(String id, String sourceIban, String destinationIban, BigDecimal amount, String description) {
        this.id = id;
        this.sourceIban = sourceIban;
        this.destinationIban = destinationIban;
        this.amount = amount;
        this.description = description;
        this.status = RtgsStatus.PENDING;
    }

    public String getId() { return id; }
    public String getSourceIban() { return sourceIban; }
    public String getDestinationIban() { return destinationIban; }
    public BigDecimal getAmount() { return amount; }
    public RtgsStatus getStatus() { return status; }
    public void setStatus(RtgsStatus status) { this.status = status; }
    public String getFailureReason() { return failureReason; }
    public void setFailureReason(String failureReason) { this.failureReason = failureReason; }
}