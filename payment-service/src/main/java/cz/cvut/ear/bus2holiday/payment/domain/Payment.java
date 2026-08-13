package cz.cvut.ear.bus2holiday.payment.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;

import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.UpdateTimestamp;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Objects;
import java.util.UUID;

@Entity
@Table(name = "payments", schema = "payment_service")
public class Payment {

    public static final String BASE_CURRENCY = "EUR";

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "payment_token", nullable = false, unique = true, updatable = false)
    private UUID paymentToken = UUID.randomUUID();

    @Column(name = "reservation_id", nullable = false, updatable = false)
    private Long reservationId;

    @Column(name = "user_id", nullable = false, updatable = false)
    private Long userId;

    @Column(nullable = false, updatable = false, precision = 10, scale = 2)
    private BigDecimal amount;

    @Column(name = "refunded_amount", nullable = false, precision = 10, scale = 2)
    private BigDecimal refundedAmount = BigDecimal.ZERO;

    @Column(nullable = false, updatable = false, length = 3)
    private String currency = BASE_CURRENCY;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private PaymentStatus status = PaymentStatus.PENDING;

    @Column(name = "payment_method_id", nullable = false, length = 100)
    private String paymentMethodId;

    @Column(name = "external_transaction_id", unique = true, length = 100)
    private String externalTransactionId;

    @Column(name = "error_message", length = 1000)
    private String errorMessage;

    @Column(name = "paid_at")
    private OffsetDateTime paidAt;

    @Column(name = "refund_transaction_id", unique = true, length = 100)
    private String refundTransactionId;

    @Column(name = "refunded_at")
    private OffsetDateTime refundedAt;

    @CreationTimestamp
    @Column(name = "created_at", nullable = false, updatable = false)
    private OffsetDateTime createdAt;

    @UpdateTimestamp
    @Column(name = "updated_at", nullable = false)
    private OffsetDateTime updatedAt;

    @Version
    @Column(nullable = false)
    private long version;

    protected Payment() {}

    private Payment(
            Long reservationId,
            Long userId,
            BigDecimal amount,
            String paymentMethodId) {
        this.reservationId = requirePositive(reservationId, "Reservation ID");
        this.userId = requirePositive(userId, "User ID");
        this.amount = requireMoney(amount, "Payment amount");
        this.paymentMethodId = requireText(paymentMethodId, "Payment method ID", 100);
    }

    public static Payment pending(
            Long reservationId,
            Long userId,
            BigDecimal amount,
            String paymentMethodId) {
        return new Payment(reservationId, userId, amount, paymentMethodId);
    }

    public void recordGatewaySession(String externalTransactionId) {
        requireStatus(PaymentStatus.PENDING);
        String validTransactionId =
                requireText(externalTransactionId, "External transaction ID", 100);
        if (this.externalTransactionId != null
                && !this.externalTransactionId.equals(validTransactionId)) {
            throw new IllegalStateException("Payment already has a different transaction ID");
        }
        this.externalTransactionId = validTransactionId;
    }

    public void complete() {
        requireStatus(PaymentStatus.PENDING);
        if (externalTransactionId == null) {
            throw new IllegalStateException("A payment cannot complete without a transaction ID");
        }
        status = PaymentStatus.COMPLETED;
        errorMessage = null;
        paidAt = OffsetDateTime.now(ZoneOffset.UTC);
    }

    public void fail(String errorMessage) {
        requireStatus(PaymentStatus.PENDING);
        status = PaymentStatus.FAILED;
        this.errorMessage = requireText(errorMessage, "Payment error", 1000);
    }

    public void cancel(String reason) {
        requireStatus(PaymentStatus.PENDING);
        status = PaymentStatus.CANCELLED;
        errorMessage = requireText(reason, "Cancellation reason", 1000);
    }

    public void refund(String externalRefundId) {
        requireStatus(PaymentStatus.COMPLETED);
        refundTransactionId = requireText(externalRefundId, "External refund ID", 100);
        status = PaymentStatus.REFUNDED;
        refundedAmount = amount;
        refundedAt = OffsetDateTime.now(ZoneOffset.UTC);
    }

    private void requireStatus(PaymentStatus expected) {
        if (status != expected) {
            throw new IllegalStateException(
                    "Payment must be " + expected + " but is " + status);
        }
    }

    private static Long requirePositive(Long value, String name) {
        if (value == null || value <= 0) {
            throw new IllegalArgumentException(name + " must be positive");
        }
        return value;
    }

    private static BigDecimal requireMoney(BigDecimal value, String name) {
        if (value == null || value.signum() <= 0) {
            throw new IllegalArgumentException(name + " must be positive");
        }
        if (value.scale() > 2 || value.precision() - value.scale() > 8) {
            throw new IllegalArgumentException(name + " must fit NUMERIC(10,2)");
        }
        return value;
    }

    private static String requireText(String value, String name, int maximumLength) {
        Objects.requireNonNull(value, name + " is required");
        if (value.isBlank()) {
            throw new IllegalArgumentException(name + " is required");
        }
        if (value.length() > maximumLength) {
            throw new IllegalArgumentException(
                    name + " must not exceed " + maximumLength + " characters");
        }
        return value;
    }

    public UUID getId() {
        return id;
    }

    public UUID getPaymentToken() {
        return paymentToken;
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

    public BigDecimal getRefundedAmount() {
        return refundedAmount;
    }

    public String getCurrency() {
        return currency;
    }

    public PaymentStatus getStatus() {
        return status;
    }

    public String getPaymentMethodId() {
        return paymentMethodId;
    }

    public String getExternalTransactionId() {
        return externalTransactionId;
    }

    public String getErrorMessage() {
        return errorMessage;
    }

    public OffsetDateTime getPaidAt() {
        return paidAt;
    }

    public String getRefundTransactionId() {
        return refundTransactionId;
    }

    public OffsetDateTime getRefundedAt() {
        return refundedAt;
    }

    public OffsetDateTime getCreatedAt() {
        return createdAt;
    }

    public OffsetDateTime getUpdatedAt() {
        return updatedAt;
    }

    public long getVersion() {
        return version;
    }
}
