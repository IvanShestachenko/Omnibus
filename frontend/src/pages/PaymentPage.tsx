import axios from 'axios';
import { useCallback, useEffect, useRef, useState } from 'react';
import { useNavigate, useParams } from 'react-router-dom';
import paymentsApi, {
  MOCK_PAYMENT_METHODS,
  type MockPaymentScenario,
  type PaymentApiError,
  type PaymentResponse,
} from '../api/payments';
import reservationsApi, { type ReservationResponse } from '../api/reservations';
import './PaymentPage.css';

type PaymentPhase =
  | 'checking'
  | 'ready'
  | 'initiating'
  | 'awaiting-confirmation'
  | 'confirming'
  | 'settling'
  | 'success'
  | 'declined'
  | 'expired'
  | 'refund-expected'
  | 'retryable-error'
  | 'unavailable';

type RetryOperation = 'check' | 'initiate' | 'confirm' | 'settlement';

interface ClassifiedPaymentError {
  phase: 'declined' | 'expired' | 'retryable-error' | 'unavailable';
  message: string;
}

const SETTLEMENT_ATTEMPTS = 12;
const SETTLEMENT_INTERVAL_MS = 1_000;
const TIMEOUT_DEMO_CLIENT_DEADLINE_MS = 300;

const SCENARIOS: Record<
  MockPaymentScenario,
  { title: string; description: string; badge: string }
> = {
  success: {
    title: 'Successful payment',
    description: 'The mock provider approves the payment and Core confirms the booking via CDC.',
    badge: 'Happy path',
  },
  decline: {
    title: 'Declined payment',
    description: 'The provider rejects the method. You can start a fresh attempt afterwards.',
    badge: 'HTTP 402',
  },
  timeout: {
    title: 'Timeout and retry',
    description: 'The first response misses the client deadline. Retry safely reuses the same payment.',
    badge: 'Idempotent retry',
  },
};

function classifyPaymentError(error: unknown): ClassifiedPaymentError {
  if (!axios.isAxiosError<PaymentApiError>(error)) {
    return {
      phase: 'unavailable',
      message: 'An unexpected payment error occurred. Please check your reservations.',
    };
  }

  const status = error.response?.status;
  const code = error.response?.data?.code;
  const serverMessage = error.response?.data?.message;

  if (status === 402 || code === 'PAYMENT_DECLINED') {
    return {
      phase: 'declined',
      message: 'The mock provider declined this payment method. No booking was confirmed.',
    };
  }

  if (status === 410 || code === 'CORE_EXPIRED') {
    return {
      phase: 'expired',
      message: 'The ten-minute payment window has expired. Please create a new reservation.',
    };
  }

  const retryableStatus = status !== undefined && [429, 502, 503, 504].includes(status);
  const clientTimeout = error.code === 'ECONNABORTED' || error.message.toLowerCase().includes('timeout');
  if (!error.response || retryableStatus || clientTimeout) {
    return {
      phase: 'retryable-error',
      message: clientTimeout
        ? 'The response timed out and the result is unknown. Retry repeats the same idempotent operation.'
        : 'A required service is temporarily unavailable. The same operation can be retried safely.',
    };
  }

  return {
    phase: 'unavailable',
    message: serverMessage || 'This payment cannot continue. Please check your reservation.',
  };
}

function wait(milliseconds: number): Promise<void> {
  return new Promise((resolve) => window.setTimeout(resolve, milliseconds));
}

function clearBookingDraft(reservation: ReservationResponse): void {
  sessionStorage.removeItem(`booking_form_${reservation.trip.id}`);
}

export function PaymentPage() {
  const { reservationId } = useParams<{ reservationId: string }>();
  const navigate = useNavigate();
  const mountedRef = useRef(true);
  const settlementRunRef = useRef(0);

  const [phase, setPhase] = useState<PaymentPhase>('checking');
  const [reservation, setReservation] = useState<ReservationResponse | null>(null);
  const [payment, setPayment] = useState<PaymentResponse | null>(null);
  const [scenario, setScenario] = useState<MockPaymentScenario>('success');
  const [retryOperation, setRetryOperation] = useState<RetryOperation | null>(null);
  const [error, setError] = useState('');

  const numericReservationId = Number(reservationId);

  const applyPaymentError = useCallback((failure: unknown, operation: RetryOperation) => {
    const classified = classifyPaymentError(failure);
    setError(classified.message);
    setRetryOperation(classified.phase === 'retryable-error' ? operation : null);
    setPhase(classified.phase);
  }, []);

  const checkReservation = useCallback(async () => {
    if (!Number.isSafeInteger(numericReservationId) || numericReservationId <= 0) {
      setError('The reservation identifier is invalid.');
      setPhase('unavailable');
      return;
    }

    setPhase('checking');
    setError('');
    setRetryOperation(null);

    try {
      const current = await reservationsApi.getById(numericReservationId);
      if (!mountedRef.current) return;

      setReservation(current);
      const status = current.status.toUpperCase();
      if (status === 'CONFIRMED' || status === 'COMPLETED') {
        clearBookingDraft(current);
        setPhase('success');
        return;
      }
      if (status === 'PENDING') {
        setPhase('ready');
        return;
      }
      if (status === 'TIMED_OUT' || status === 'EXPIRED') {
        setError('The ten-minute payment window has expired. Please create a new reservation.');
        setPhase('expired');
        return;
      }

      setError(`This reservation is ${current.status.toLowerCase()} and cannot be paid.`);
      setPhase('unavailable');
    } catch (failure) {
      if (mountedRef.current) applyPaymentError(failure, 'check');
    }
  }, [applyPaymentError, numericReservationId]);

  const settleReservation = useCallback(async () => {
    const run = ++settlementRunRef.current;
    setPhase('settling');
    setError('');
    setRetryOperation(null);

    for (let attempt = 0; attempt < SETTLEMENT_ATTEMPTS; attempt += 1) {
      if (!mountedRef.current || run !== settlementRunRef.current) return;

      try {
        const current = await reservationsApi.getById(numericReservationId);
        if (!mountedRef.current || run !== settlementRunRef.current) return;

        setReservation(current);
        const status = current.status.toUpperCase();
        if (status === 'CONFIRMED' || status === 'COMPLETED') {
          clearBookingDraft(current);
          setPhase('success');
          return;
        }
        if (status === 'TIMED_OUT' || status === 'EXPIRED' || status === 'CANCELLED') {
          setError(
            'The reservation closed before settlement. The completed payment will follow the automatic refund command flow.',
          );
          setPhase('refund-expected');
          return;
        }
        if (status !== 'PENDING') {
          setError(`Settlement stopped because the reservation is ${current.status.toLowerCase()}.`);
          setPhase('unavailable');
          return;
        }
      } catch (failure) {
        const classified = classifyPaymentError(failure);
        if (classified.phase !== 'retryable-error') {
          setError(classified.message);
          setPhase(classified.phase);
          return;
        }
      }

      if (attempt + 1 < SETTLEMENT_ATTEMPTS) {
        await wait(SETTLEMENT_INTERVAL_MS);
      }
    }

    if (!mountedRef.current || run !== settlementRunRef.current) return;
    setError(
      'The payment was accepted, but booking confirmation is still processing. Retry checks settlement only; it never charges again.',
    );
    setRetryOperation('settlement');
    setPhase('retryable-error');
  }, [numericReservationId]);

  const initiatePayment = useCallback(async (
    retryingTimedOutRequest = false,
  ) => {
    if (!Number.isSafeInteger(numericReservationId) || numericReservationId <= 0) return;

    setPhase('initiating');
    setError('');
    setRetryOperation(null);

    const paymentMethodId = MOCK_PAYMENT_METHODS[scenario];
    const timeoutMs = scenario === 'timeout' && !retryingTimedOutRequest
      ? TIMEOUT_DEMO_CLIENT_DEADLINE_MS
      : undefined;

    try {
      const initiated = await paymentsApi.initiate(
        numericReservationId,
        paymentMethodId,
        timeoutMs,
      );
      if (!mountedRef.current) return;

      setPayment(initiated);
      if (initiated.status === 'COMPLETED') {
        await settleReservation();
        return;
      }
      if (initiated.status === 'PENDING' && initiated.nextAction === 'CONFIRM_PAYMENT') {
        setPhase('awaiting-confirmation');
        return;
      }
      if (initiated.status === 'FAILED') {
        setError('The mock provider declined this payment method.');
        setPhase('declined');
        return;
      }

      setError(`Payment cannot continue from status ${initiated.status}.`);
      setPhase('unavailable');
    } catch (failure) {
      if (mountedRef.current) applyPaymentError(failure, 'initiate');
    }
  }, [applyPaymentError, numericReservationId, scenario, settleReservation]);

  const confirmPayment = useCallback(async () => {
    if (!payment?.paymentToken) {
      setError('The payment session is missing. Start a new payment attempt.');
      setPhase('unavailable');
      return;
    }

    setPhase('confirming');
    setError('');
    setRetryOperation(null);

    try {
      const confirmed = await paymentsApi.confirm(payment.paymentToken);
      if (!mountedRef.current) return;

      setPayment(confirmed);
      if (confirmed.status === 'COMPLETED') {
        await settleReservation();
        return;
      }

      setError(`Provider confirmation returned ${confirmed.status}.`);
      setPhase(confirmed.status === 'FAILED' ? 'declined' : 'unavailable');
    } catch (failure) {
      if (mountedRef.current) applyPaymentError(failure, 'confirm');
    }
  }, [applyPaymentError, payment, settleReservation]);

  useEffect(() => {
    mountedRef.current = true;
    const checkTimer = window.setTimeout(() => void checkReservation(), 0);
    return () => {
      window.clearTimeout(checkTimer);
      mountedRef.current = false;
      settlementRunRef.current += 1;
    };
  }, [checkReservation]);

  const retry = () => {
    switch (retryOperation) {
      case 'check':
        void checkReservation();
        break;
      case 'initiate':
        void initiatePayment(true);
        break;
      case 'confirm':
        void confirmPayment();
        break;
      case 'settlement':
        void settleReservation();
        break;
      default:
        setPhase('ready');
    }
  };

  const startAnotherAttempt = () => {
    settlementRunRef.current += 1;
    setPayment(null);
    setScenario('success');
    setRetryOperation(null);
    setError('');
    setPhase('ready');
  };

  const amount = payment?.amount ?? reservation?.totalAmount;
  const currency = payment?.currency ?? 'EUR';
  const formattedAmount = amount === undefined
    ? '—'
    : new Intl.NumberFormat('en-US', { style: 'currency', currency }).format(amount);
  const paymentAccepted = ['settling', 'success', 'refund-expected'].includes(phase);
  const paymentStarted = payment !== null || ['initiating', 'confirming'].includes(phase);

  return (
    <div className="payment-page">
      <section className="payment-card" aria-labelledby="payment-heading">
        <header className="payment-header">
          <span className="payment-eyebrow">Two-phase payment demo</span>
          <h1 id="payment-heading">Complete your booking</h1>
          <p>
            Payment confirmation is handled by the Payment Service. Booking confirmation follows
            asynchronously through Debezium, Kafka and the Core settlement consumer.
          </p>
        </header>

        <dl className="payment-summary">
          <div>
            <dt>Booking</dt>
            <dd>{reservation?.bookingReference || `#${reservationId || '—'}`}</dd>
          </div>
          <div>
            <dt>Amount</dt>
            <dd>{formattedAmount}</dd>
          </div>
          <div>
            <dt>Payment window</dt>
            <dd>10 minutes</dd>
          </div>
        </dl>

        <ol className="payment-steps" aria-label="Payment progress">
          <li className="complete">
            <span>1</span>
            Reservation created
          </li>
          <li className={paymentAccepted ? 'complete' : paymentStarted ? 'active' : ''}>
            <span>2</span>
            Provider result
          </li>
          <li className={phase === 'success' ? 'complete' : phase === 'settling' ? 'active' : ''}>
            <span>3</span>
            Booking settlement
          </li>
        </ol>

        <div className={`payment-state payment-state-${phase}`} aria-live="polite">
          {phase === 'checking' && (
            <div className="payment-centered-state">
              <span className="payment-spinner" aria-hidden="true" />
              <h2>Checking reservation</h2>
              <p>Verifying ownership, status and the remaining payment window.</p>
            </div>
          )}

          {phase === 'ready' && (
            <>
              <div className="payment-state-heading">
                <div>
                  <span className="payment-state-kicker">Choose a teaching scenario</span>
                  <h2>Mock provider behaviour</h2>
                </div>
                <span className="payment-secure-badge">RS256 secured</span>
              </div>

              <div className="payment-scenarios">
                {(Object.keys(SCENARIOS) as MockPaymentScenario[]).map((key) => {
                  const option = SCENARIOS[key];
                  return (
                    <button
                      type="button"
                      key={key}
                      className={`payment-scenario ${scenario === key ? 'selected' : ''}`}
                      onClick={() => setScenario(key)}
                      aria-pressed={scenario === key}
                    >
                      <span className="payment-scenario-radio" aria-hidden="true" />
                      <span className="payment-scenario-copy">
                        <strong>{option.title}</strong>
                        <small>{option.description}</small>
                      </span>
                      <span className="payment-scenario-badge">{option.badge}</span>
                    </button>
                  );
                })}
              </div>

              <button
                type="button"
                className="payment-primary-action"
                onClick={() => void initiatePayment(false)}
              >
                Start payment · {formattedAmount}
              </button>
            </>
          )}

          {(phase === 'initiating' || phase === 'confirming') && (
            <div className="payment-centered-state">
              <span className="payment-spinner" aria-hidden="true" />
              <h2>{phase === 'initiating' ? 'Opening provider session' : 'Reading provider result'}</h2>
              <p>
                {phase === 'initiating'
                  ? 'Creating or reusing one idempotent payment for this reservation.'
                  : 'The provider result becomes the financial source of truth.'}
              </p>
            </div>
          )}

          {phase === 'awaiting-confirmation' && payment && (
            <div className="payment-centered-state">
              <span className="payment-status-symbol info" aria-hidden="true">→</span>
              <h2>Provider session created</h2>
              <p>Confirm the mock provider result. Repeating this step with the same token is safe.</p>
              <code className="payment-token">{payment.paymentToken}</code>
              <button
                type="button"
                className="payment-primary-action"
                onClick={() => void confirmPayment()}
              >
                Confirm payment
              </button>
            </div>
          )}

          {phase === 'settling' && (
            <div className="payment-centered-state">
              <span className="payment-spinner" aria-hidden="true" />
              <h2>Payment accepted</h2>
              <p>
                Waiting for Debezium and Kafka to deliver the completed payment to Core. No second
                charge is created while this status is checked.
              </p>
            </div>
          )}

          {phase === 'success' && (
            <div className="payment-centered-state">
              <span className="payment-status-symbol success" aria-hidden="true">✓</span>
              <h2>Booking confirmed</h2>
              <p>Both the provider payment and the asynchronous Core settlement are complete.</p>
              <button
                type="button"
                className="payment-primary-action"
                onClick={() => navigate('/reservations', { replace: true })}
              >
                View reservation
              </button>
            </div>
          )}

          {phase === 'declined' && (
            <div className="payment-centered-state">
              <span className="payment-status-symbol error" aria-hidden="true">×</span>
              <h2>Payment declined</h2>
              <p>{error}</p>
              <button type="button" className="payment-primary-action" onClick={startAnotherAttempt}>
                Try another method
              </button>
            </div>
          )}

          {phase === 'retryable-error' && (
            <div className="payment-centered-state">
              <span className="payment-status-symbol warning" aria-hidden="true">!</span>
              <h2>Safe to retry</h2>
              <p>{error}</p>
              <div className="payment-actions">
                <button type="button" className="payment-primary-action" onClick={retry}>
                  Retry last operation
                </button>
                <button
                  type="button"
                  className="payment-secondary-action"
                  onClick={() => navigate('/reservations')}
                >
                  Check reservations
                </button>
              </div>
            </div>
          )}

          {phase === 'expired' && (
            <div className="payment-centered-state">
              <span className="payment-status-symbol warning" aria-hidden="true">⌛</span>
              <h2>Reservation expired</h2>
              <p>{error}</p>
              <div className="payment-actions">
                <button type="button" className="payment-primary-action" onClick={() => navigate('/search')}>
                  Find another trip
                </button>
                <button type="button" className="payment-secondary-action" onClick={() => navigate('/reservations')}>
                  View reservations
                </button>
              </div>
            </div>
          )}

          {phase === 'refund-expected' && (
            <div className="payment-centered-state">
              <span className="payment-status-symbol warning" aria-hidden="true">↩</span>
              <h2>Automatic refund expected</h2>
              <p>{error}</p>
              <button
                type="button"
                className="payment-primary-action"
                onClick={() => navigate('/reservations')}
              >
                View reservation status
              </button>
            </div>
          )}

          {phase === 'unavailable' && (
            <div className="payment-centered-state">
              <span className="payment-status-symbol error" aria-hidden="true">×</span>
              <h2>Payment unavailable</h2>
              <p>{error}</p>
              <button
                type="button"
                className="payment-secondary-action"
                onClick={() => navigate('/reservations', { replace: true })}
              >
                View reservations
              </button>
            </div>
          )}
        </div>

        <footer className="payment-footnote">
          Demo provider only — no card data or real money is processed.
        </footer>
      </section>
    </div>
  );
}

export default PaymentPage;
