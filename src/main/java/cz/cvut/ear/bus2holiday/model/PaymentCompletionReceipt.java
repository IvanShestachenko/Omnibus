package cz.cvut.ear.bus2holiday.model;

import cz.cvut.ear.bus2holiday.messaging.payment.PaymentCompletedEvent;
import cz.cvut.ear.bus2holiday.model.enums.PaymentCompletionOutcome;
import cz.cvut.ear.bus2holiday.model.enums.ReservationStatus;
import cz.cvut.ear.bus2holiday.model.enums.TripStatus;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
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
@Table(name = "payment_completion_receipt")
public class PaymentCompletionReceipt implements Persistable<UUID> {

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

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, updatable = false, length = 32)
    private PaymentCompletionOutcome outcome;

    @Column(updatable = false, length = 64)
    private String reason;

    @Enumerated(EnumType.STRING)
    @Column(name = "reservation_status", updatable = false, length = 32)
    private ReservationStatus reservationStatus;

    @Enumerated(EnumType.STRING)
    @Column(name = "trip_status", updatable = false, length = 32)
    private TripStatus tripStatus;

    @CreationTimestamp
    @Column(name = "processed_at", nullable = false, updatable = false)
    private OffsetDateTime processedAt;

    @Transient
    private boolean newReceipt = true;

    protected PaymentCompletionReceipt() {}

    private PaymentCompletionReceipt(
            PaymentCompletedEvent payment,
            PaymentCompletionOutcome outcome,
            String reason,
            ReservationStatus reservationStatus,
            TripStatus tripStatus) {
        this.paymentId = payment.paymentId();
        this.reservationId = payment.reservationId();
        this.userId = payment.userId();
        this.amount = payment.amount();
        this.currency = payment.currency();
        this.externalTransactionId = payment.externalTransactionId();
        this.paidAt = payment.paidAt();
        this.outcome = outcome;
        this.reason = reason;
        this.reservationStatus = reservationStatus;
        this.tripStatus = tripStatus;
    }

    public static PaymentCompletionReceipt confirmed(
            PaymentCompletedEvent payment, TripStatus tripStatus) {
        return new PaymentCompletionReceipt(
                payment,
                PaymentCompletionOutcome.CONFIRMED,
                null,
                ReservationStatus.CONFIRMED,
                tripStatus);
    }

    public static PaymentCompletionReceipt refundRequired(
            PaymentCompletedEvent payment,
            String reason,
            ReservationStatus reservationStatus,
            TripStatus tripStatus) {
        return new PaymentCompletionReceipt(
                payment,
                PaymentCompletionOutcome.REFUND_REQUIRED,
                reason,
                reservationStatus,
                tripStatus);
    }

    public boolean matches(PaymentCompletedEvent payment) {
        return paymentId.equals(payment.paymentId())
                && reservationId.equals(payment.reservationId())
                && userId.equals(payment.userId())
                && amount.compareTo(payment.amount()) == 0
                && currency.equals(payment.currency())
                && externalTransactionId.equals(payment.externalTransactionId())
                && paidAt.isEqual(payment.paidAt());
    }

    public UUID getPaymentId() {
        return paymentId;
    }

    public Long getReservationId() {
        return reservationId;
    }

    public Long getUserId() {
        return userId;
    }

    public BigDecimal getAmount() {
        return amount;
    }

    public String getCurrency() {
        return currency;
    }

    public String getExternalTransactionId() {
        return externalTransactionId;
    }

    public OffsetDateTime getPaidAt() {
        return paidAt;
    }

    @Override
    public UUID getId() {
        return paymentId;
    }

    @Override
    public boolean isNew() {
        return newReceipt;
    }

    @PostLoad
    @PostPersist
    private void markPersisted() {
        newReceipt = false;
    }

    public PaymentCompletionOutcome getOutcome() {
        return outcome;
    }

    public String getReason() {
        return reason;
    }

    public ReservationStatus getReservationStatus() {
        return reservationStatus;
    }

    public TripStatus getTripStatus() {
        return tripStatus;
    }
}
