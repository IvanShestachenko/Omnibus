package cz.cvut.ear.bus2holiday.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.PostLoad;
import jakarta.persistence.PostPersist;
import jakarta.persistence.Table;
import jakarta.persistence.Transient;

import org.hibernate.annotations.CreationTimestamp;
import org.springframework.data.domain.Persistable;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.UUID;

@Entity
@Table(name = "payment_refund_command")
public class PaymentRefundCommand implements Persistable<UUID> {

    @Id
    @Column(name = "payment_id", nullable = false, updatable = false)
    private UUID paymentId;

    @Column(name = "reservation_id", nullable = false, updatable = false)
    private Long reservationId;

    @Column(name = "user_id", nullable = false, updatable = false)
    private Long userId;

    @Column(nullable = false, updatable = false, precision = 10, scale = 2)
    private BigDecimal amount;

    @Column(nullable = false, updatable = false, length = 3)
    private String currency;

    @Column(name = "external_transaction_id", nullable = false, updatable = false, length = 100)
    private String externalTransactionId;

    @Column(name = "paid_at", nullable = false, updatable = false)
    private OffsetDateTime paidAt;

    @Column(nullable = false, updatable = false, length = 64)
    private String reason;

    @CreationTimestamp
    @Column(name = "requested_at", nullable = false, updatable = false)
    private OffsetDateTime requestedAt;

    @Transient
    private boolean newCommand = true;

    protected PaymentRefundCommand() {}

    private PaymentRefundCommand(PaymentCompletionReceipt receipt, String reason) {
        this.paymentId = receipt.getPaymentId();
        this.reservationId = receipt.getReservationId();
        this.userId = receipt.getUserId();
        this.amount = receipt.getAmount();
        this.currency = receipt.getCurrency();
        this.externalTransactionId = receipt.getExternalTransactionId();
        this.paidAt = receipt.getPaidAt();
        this.reason = reason;
    }

    public static PaymentRefundCommand from(PaymentCompletionReceipt receipt, String reason) {
        return new PaymentRefundCommand(receipt, reason);
    }

    public boolean matches(PaymentCompletionReceipt receipt) {
        return paymentId.equals(receipt.getPaymentId())
                && reservationId.equals(receipt.getReservationId())
                && userId.equals(receipt.getUserId())
                && amount.compareTo(receipt.getAmount()) == 0
                && currency.equals(receipt.getCurrency())
                && externalTransactionId.equals(receipt.getExternalTransactionId())
                && paidAt.isEqual(receipt.getPaidAt());
    }

    @Override
    public UUID getId() {
        return paymentId;
    }

    @Override
    public boolean isNew() {
        return newCommand;
    }

    @PostLoad
    @PostPersist
    private void markPersisted() {
        newCommand = false;
    }
}
