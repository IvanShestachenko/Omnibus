import axios from 'axios';
import { useCallback, useEffect, useRef, useState } from 'react';
import { useNavigate, useParams } from 'react-router-dom';
import { Elements } from '@stripe/react-stripe-js';
import type { Stripe, StripeElements } from '@stripe/stripe-js';
import { loadStripe } from '@stripe/stripe-js/pure';
import paymentsApi, {
  type PaymentApiError,
  type PaymentConfig,
} from '../api/payments';
import reservationsApi, { type ReservationResponse } from '../api/reservations';
import { StripeCardForm } from '../components/payment/StripeCardForm';
import './PaymentPage.css';

type PaymentPhase =
  | 'checking'
  | 'not-configured'
  | 'ready'
  | 'initiating'
  | 'confirming'
  | 'resume'
  | 'settling'
  | 'success'
  | 'declined'
  | 'expired'
  | 'refund-expected'
  | 'retryable-error'
  | 'unavailable';

type RetryOperation = 'check' | 'resume' | 'confirm' | 'settlement';

interface ClassifiedPaymentError {
  phase: 'declined' | 'expired' | 'not-configured' | 'retryable-error' | 'unavailable';
  message: string;
}

/**
 * The attempt in progress for one reservation, kept for this browser tab only. It lets a reload,
 * or a return from the bank's authentication page, resume the same payment instead of starting a
 * second one. It holds identifiers only, never card data or the client secret.
 */
interface StoredAttempt {
  paymentMethodId: string;
  paymentToken?: string;
}

const SETTLEMENT_ATTEMPTS = 12;
const SETTLEMENT_INTERVAL_MS = 1_000;
const WINDOW_EXPIRED_MESSAGE =
  'The ten-minute payment window has expired. Please create a new reservation.';

const stripeLoaders = new Map<string, Promise<Stripe | null>>();

function stripeFor(publishableKey: string): Promise<Stripe | null> {
  let loader = stripeLoaders.get(publishableKey);
  if (!loader) {
    // The `pure` entry point loads Stripe.js only here, so no third-party script runs on a
    // deployment without payments.
    loader = loadStripe(publishableKey);
    stripeLoaders.set(publishableKey, loader);
  }
  return loader;
}

function attemptKey(reservationId: number): string {
  return `payment_attempt_${reservationId}`;
}

function readAttempt(reservationId: number): StoredAttempt | null {
  try {
    const raw = sessionStorage.getItem(attemptKey(reservationId));
    if (!raw) return null;
    const parsed = JSON.parse(raw) as Partial<StoredAttempt>;
    return typeof parsed.paymentMethodId === 'string' ? (parsed as StoredAttempt) : null;
  } catch {
    return null;
  }
}

function writeAttempt(reservationId: number, attempt: StoredAttempt): void {
  try {
    sessionStorage.setItem(attemptKey(reservationId), JSON.stringify(attempt));
  } catch {
    // Without storage a reload starts over; the server still refuses a parallel payment.
  }
}

function clearAttempt(reservationId: number): void {
  try {
    sessionStorage.removeItem(attemptKey(reservationId));
  } catch {
    // Nothing to clean up.
  }
}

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

  if (code === 'PAYMENT_NOT_CONFIGURED') {
    return {
      phase: 'not-configured',
      message: 'Online payment is not set up for this site yet.',
    };
  }

  if (status === 402 || code === 'PAYMENT_DECLINED') {
    return {
      phase: 'declined',
      message: 'Your card was declined. No money was taken and the booking is not confirmed yet.',
    };
  }

  if (status === 410 || code === 'CORE_EXPIRED') {
    return { phase: 'expired', message: WINDOW_EXPIRED_MESSAGE };
  }

  if (code === 'PAYMENT_ALREADY_IN_PROGRESS') {
    return {
      phase: 'unavailable',
      message:
        'A payment for this booking was already started in another window. Finish it there, or wait for the payment window to close.',
    };
  }

  const retryableStatus = status !== undefined && [429, 502, 503, 504].includes(status);
  const clientTimeout = error.code === 'ECONNABORTED' || error.message.toLowerCase().includes('timeout');
  if (!error.response || retryableStatus || clientTimeout) {
    return {
      phase: 'retryable-error',
      message: clientTimeout
        ? 'The payment service did not answer in time. Retrying continues the same payment, so you will not be charged twice.'
        : 'The payment service is temporarily unavailable. Retrying continues the same payment, so you will not be charged twice.',
    };
  }

  return {
    phase: 'unavailable',
    message: serverMessage || 'This payment cannot continue. Please check your reservation.',
  };
}

function isStateConflict(error: unknown): boolean {
  return axios.isAxiosError<PaymentApiError>(error)
    && error.response?.data?.code === 'PAYMENT_STATE_CONFLICT';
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
  const [config, setConfig] = useState<PaymentConfig | null>(null);
  const [stripePromise, setStripePromise] = useState<Promise<Stripe | null> | null>(null);
  const [retryOperation, setRetryOperation] = useState<RetryOperation | null>(null);
  const [error, setError] = useState('');
  const [formError, setFormError] = useState('');

  const numericReservationId = Number(reservationId);

  const applyPaymentError = useCallback((failure: unknown, operation: RetryOperation) => {
    const classified = classifyPaymentError(failure);
    if (classified.phase === 'declined' || classified.phase === 'expired') {
      clearAttempt(numericReservationId);
    }
    setError(classified.message);
    setRetryOperation(classified.phase === 'retryable-error' ? operation : null);
    setPhase(classified.phase);
  }, [numericReservationId]);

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
          clearAttempt(numericReservationId);
          setPhase('success');
          return;
        }
        if (status === 'TIMED_OUT' || status === 'EXPIRED' || status === 'CANCELLED') {
          clearAttempt(numericReservationId);
          setError(
            'The reservation closed before the payment was matched to it. The payment will be refunded automatically.',
          );
          setPhase('refund-expected');
          return;
        }
        if (status !== 'PENDING') {
          setError(`Confirmation stopped because the reservation is ${current.status.toLowerCase()}.`);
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
      'Your payment went through, but the booking confirmation is taking longer than usual. Checking again never charges you a second time.',
    );
    setRetryOperation('settlement');
    setPhase('retryable-error');
  }, [numericReservationId]);

  /** Asks the Payment Service for the provider's verdict on the stored attempt. */
  const confirmWithServer = useCallback(async (paymentToken: string, providerMessage?: string) => {
    setPhase('confirming');
    setError('');
    setRetryOperation(null);

    try {
      const confirmed = await paymentsApi.confirm(paymentToken);
      if (!mountedRef.current) return;

      if (confirmed.status === 'COMPLETED') {
        await settleReservation();
        return;
      }
      setError(`The payment could not be completed (status ${confirmed.status.toLowerCase()}).`);
      setPhase('unavailable');
    } catch (failure) {
      if (!mountedRef.current) return;
      if (isStateConflict(failure)) {
        // The provider is still waiting, typically for the bank's authentication step.
        setPhase('resume');
        return;
      }
      const classified = classifyPaymentError(failure);
      if (classified.phase === 'declined' && providerMessage) {
        clearAttempt(numericReservationId);
        setError(providerMessage);
        setPhase('declined');
        return;
      }
      applyPaymentError(failure, 'confirm');
    }
  }, [applyPaymentError, numericReservationId, settleReservation]);

  /**
   * Opens (or resumes) the payment for this card on the server, then lets Stripe.js confirm it,
   * which is where 3-D Secure happens. The server decides the outcome either way.
   */
  const authorise = useCallback(async (stripe: Stripe, paymentMethodId: string) => {
    setPhase('initiating');
    setError('');
    setFormError('');
    setRetryOperation(null);
    writeAttempt(numericReservationId, { paymentMethodId });

    let paymentToken: string;
    let clientSecret: string | null;
    try {
      const initiated = await paymentsApi.initiate(numericReservationId, paymentMethodId);
      if (!mountedRef.current) return;

      paymentToken = initiated.paymentToken;
      clientSecret = initiated.clientSecret;
      writeAttempt(numericReservationId, { paymentMethodId, paymentToken });

      if (initiated.status === 'COMPLETED') {
        await settleReservation();
        return;
      }
      if (initiated.status !== 'PENDING' || !clientSecret) {
        setError('The payment could not be started. Please try again.');
        setPhase('unavailable');
        return;
      }
    } catch (failure) {
      if (mountedRef.current) applyPaymentError(failure, 'resume');
      return;
    }

    setPhase('confirming');
    const result = await stripe.confirmPayment({
      clientSecret,
      confirmParams: {
        payment_method: paymentMethodId,
        return_url: `${window.location.origin}/payment/${numericReservationId}`,
      },
      redirect: 'if_required',
    });
    if (!mountedRef.current) return;

    await confirmWithServer(paymentToken, result.error?.message);
  }, [applyPaymentError, confirmWithServer, numericReservationId, settleReservation]);

  const pay = useCallback(async (stripe: Stripe, elements: StripeElements) => {
    setFormError('');
    setPhase('initiating');

    const { error: submitError } = await elements.submit();
    if (submitError) {
      if (mountedRef.current) {
        setFormError(submitError.message ?? 'Please check your card details.');
        setPhase('ready');
      }
      return;
    }

    const { error: methodError, paymentMethod } = await stripe.createPaymentMethod({ elements });
    if (!mountedRef.current) return;
    if (methodError || !paymentMethod) {
      setFormError(methodError?.message ?? 'Your card details could not be used. Please try again.');
      setPhase('ready');
      return;
    }

    await authorise(stripe, paymentMethod.id);
  }, [authorise]);

  const resumeAttempt = useCallback(async () => {
    const attempt = readAttempt(numericReservationId);
    const stripe = stripePromise ? await stripePromise : null;
    if (!mountedRef.current) return;
    if (!attempt || !stripe) {
      setPhase('ready');
      return;
    }
    await authorise(stripe, attempt.paymentMethodId);
  }, [authorise, numericReservationId, stripePromise]);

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
      const [current, paymentConfig] = await Promise.all([
        reservationsApi.getById(numericReservationId),
        paymentsApi.config(),
      ]);
      if (!mountedRef.current) return;

      setReservation(current);
      setConfig(paymentConfig);
      const status = current.status.toUpperCase();
      if (status === 'CONFIRMED' || status === 'COMPLETED') {
        clearBookingDraft(current);
        clearAttempt(numericReservationId);
        setPhase('success');
        return;
      }
      if (status === 'TIMED_OUT' || status === 'EXPIRED') {
        clearAttempt(numericReservationId);
        setError(WINDOW_EXPIRED_MESSAGE);
        setPhase('expired');
        return;
      }
      if (status !== 'PENDING') {
        setError(`This reservation is ${current.status.toLowerCase()} and cannot be paid.`);
        setPhase('unavailable');
        return;
      }

      if (!paymentConfig.enabled) {
        setPhase('not-configured');
        return;
      }

      const loader = stripeFor(paymentConfig.publishableKey);
      setStripePromise(loader);
      const stripe = await loader;
      if (!mountedRef.current) return;
      if (!stripe) {
        setError('The secure card form could not be loaded.');
        setPhase('unavailable');
        return;
      }

      const attempt = readAttempt(numericReservationId);
      if (attempt?.paymentToken) {
        await confirmWithServer(attempt.paymentToken);
        return;
      }
      setPhase('ready');
    } catch (failure) {
      if (!mountedRef.current) return;
      if (!axios.isAxiosError(failure)) {
        // loadStripe rejects when js.stripe.com cannot be reached, often because of a blocker.
        setError(
          'The secure card form could not be loaded. Check your connection or content blocker, then retry.',
        );
        setRetryOperation('check');
        setPhase('retryable-error');
        return;
      }
      applyPaymentError(failure, 'check');
    }
  }, [applyPaymentError, confirmWithServer, numericReservationId]);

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
      case 'resume':
        void resumeAttempt();
        break;
      case 'confirm': {
        const token = readAttempt(numericReservationId)?.paymentToken;
        if (token) void confirmWithServer(token);
        else setPhase('ready');
        break;
      }
      case 'settlement':
        void settleReservation();
        break;
      default:
        setPhase('ready');
    }
  };

  const startAnotherAttempt = () => {
    settlementRunRef.current += 1;
    clearAttempt(numericReservationId);
    setRetryOperation(null);
    setError('');
    setFormError('');
    setPhase('ready');
  };

  const amount = reservation?.totalAmount;
  const currency = 'EUR';
  const formattedAmount = amount === undefined
    ? '—'
    : new Intl.NumberFormat('en-US', { style: 'currency', currency }).format(amount);
  const amountInCents = amount === undefined ? 0 : Math.round(amount * 100);
  const testMode = config?.enabled === true && config.publishableKey.startsWith('pk_test_');
  const showCardForm = ['ready', 'initiating', 'confirming'].includes(phase)
    && config?.enabled === true
    && stripePromise !== null
    && amountInCents > 0;
  const paymentDone = ['settling', 'success', 'refund-expected'].includes(phase);
  const paymentStarted = ['initiating', 'confirming', 'resume'].includes(phase);

  return (
    <div className="payment-page">
      <section className="payment-card" aria-labelledby="payment-heading">
        <header className="payment-header">
          <span className="payment-eyebrow">Checkout</span>
          <h1 id="payment-heading">Complete your booking</h1>
          <p>Pay for your reservation to confirm the seats. The booking is confirmed once the payment goes through.</p>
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
            Seats reserved
          </li>
          <li className={paymentDone ? 'complete' : paymentStarted ? 'active' : ''}>
            <span>2</span>
            Payment
          </li>
          <li className={phase === 'success' ? 'complete' : phase === 'settling' ? 'active' : ''}>
            <span>3</span>
            Booking confirmed
          </li>
        </ol>

        <div className={`payment-state payment-state-${phase}`} aria-live="polite">
          {phase === 'checking' && (
            <div className="payment-centered-state">
              <span className="payment-spinner" aria-hidden="true" />
              <h2>Checking reservation</h2>
              <p>Making sure the seats are still held for you.</p>
            </div>
          )}

          {phase === 'not-configured' && (
            <div className="payment-centered-state">
              <span className="payment-status-symbol info" aria-hidden="true">i</span>
              <h2>Online payment is not set up yet</h2>
              <p>
                This site cannot take card payments yet, so the booking cannot be paid here and
                nothing will be charged. The seats are released automatically when the payment
                window ends.
              </p>
              <button
                type="button"
                className="payment-secondary-action"
                onClick={() => navigate('/reservations', { replace: true })}
              >
                View reservations
              </button>
            </div>
          )}

          {showCardForm && stripePromise && (
            <>
              <div className="payment-state-heading">
                <div>
                  <span className="payment-state-kicker">Pay by card</span>
                  <h2>Card details</h2>
                </div>
                {testMode && <span className="payment-test-badge">Test mode</span>}
              </div>

              <Elements
                stripe={stripePromise}
                options={{
                  mode: 'payment',
                  amount: amountInCents,
                  currency: 'eur',
                  paymentMethodCreation: 'manual',
                  allowedPaymentMethodTypes: ['card'],
                  appearance: {
                    theme: 'stripe',
                    variables: {
                      colorPrimary: '#132968',
                      colorText: '#1A202C',
                      colorDanger: '#EF4444',
                      borderRadius: '10px',
                      fontFamily: "Inter, -apple-system, BlinkMacSystemFont, 'Segoe UI', Roboto, sans-serif",
                    },
                  },
                }}
              >
                <StripeCardForm
                  submitLabel={`Pay ${formattedAmount}`}
                  busy={phase !== 'ready'}
                  busyLabel={phase === 'confirming' ? 'Confirming with your bank…' : 'Processing…'}
                  onPay={pay}
                  onLoadError={() => {
                    setError(
                      'The secure card form could not be loaded. Check your connection or content blocker, then retry.',
                    );
                    setRetryOperation('check');
                    setPhase('retryable-error');
                  }}
                />
              </Elements>

              {formError && <p className="payment-form-error" role="alert">{formError}</p>}
            </>
          )}

          {phase === 'resume' && (
            <div className="payment-centered-state">
              <span className="payment-status-symbol info" aria-hidden="true">→</span>
              <h2>Finish your payment</h2>
              <p>Your bank still needs you to confirm this payment. Continuing reuses the same payment, so you will not be charged twice.</p>
              <div className="payment-actions">
                <button type="button" className="payment-primary-action" onClick={() => void resumeAttempt()}>
                  Continue payment
                </button>
                <button
                  type="button"
                  className="payment-secondary-action"
                  onClick={() => navigate('/reservations')}
                >
                  View reservations
                </button>
              </div>
            </div>
          )}

          {phase === 'settling' && (
            <div className="payment-centered-state">
              <span className="payment-spinner" aria-hidden="true" />
              <h2>Payment received</h2>
              <p>Confirming your booking. This usually takes a few seconds.</p>
            </div>
          )}

          {phase === 'success' && (
            <div className="payment-centered-state">
              <span className="payment-status-symbol success" aria-hidden="true">✓</span>
              <h2>Booking confirmed</h2>
              <p>Your payment went through and the seats are yours.</p>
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
                Try another card
              </button>
            </div>
          )}

          {phase === 'retryable-error' && (
            <div className="payment-centered-state">
              <span className="payment-status-symbol warning" aria-hidden="true">!</span>
              <h2>Something went wrong</h2>
              <p>{error}</p>
              <div className="payment-actions">
                <button type="button" className="payment-primary-action" onClick={retry}>
                  Retry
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
              <h2>Refund on its way</h2>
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

        {config?.enabled && (
          <footer className="payment-footnote">
            {testMode
              ? 'Stripe test mode: use a Stripe test card. No real money is charged.'
              : 'Card details are entered in a form hosted by Stripe and never reach Omnibus servers.'}
          </footer>
        )}
      </section>
    </div>
  );
}

export default PaymentPage;
