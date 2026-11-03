import { useState, type FormEvent } from 'react';
import { PaymentElement, useElements, useStripe } from '@stripe/react-stripe-js';
import type { Stripe, StripeElements } from '@stripe/stripe-js';

interface StripeCardFormProps {
  submitLabel: string;
  busy: boolean;
  busyLabel: string;
  /** Called with a ready Stripe instance once the customer submits valid card details. */
  onPay: (stripe: Stripe, elements: StripeElements) => Promise<void>;
  /** Stripe could not render the form, for example because the publishable key is wrong. */
  onLoadError: () => void;
}

/**
 * Card form rendered by Stripe's Payment Element. Card details are typed into Stripe's own iframe
 * and go to Stripe directly; this component only ever sees the resulting PaymentMethod.
 * Must be rendered inside an `<Elements>` provider.
 */
export function StripeCardForm({
  submitLabel,
  busy,
  busyLabel,
  onPay,
  onLoadError,
}: StripeCardFormProps) {
  const stripe = useStripe();
  const elements = useElements();
  const [ready, setReady] = useState(false);

  const handleSubmit = (event: FormEvent<HTMLFormElement>) => {
    event.preventDefault();
    if (!stripe || !elements || busy) return;
    void onPay(stripe, elements);
  };

  return (
    <form className="payment-card-form" onSubmit={handleSubmit} aria-busy={busy}>
      <div className="payment-element-frame">
        <PaymentElement
          options={{ layout: 'tabs', readOnly: busy }}
          onReady={() => setReady(true)}
          onLoadError={onLoadError}
        />
        {!ready && (
          <div className="payment-element-loading" aria-hidden="true">
            <span className="payment-spinner" />
          </div>
        )}
      </div>

      <button
        type="submit"
        className="payment-primary-action payment-submit"
        disabled={!stripe || !elements || !ready || busy}
      >
        {busy ? busyLabel : submitLabel}
      </button>
    </form>
  );
}

export default StripeCardForm;
