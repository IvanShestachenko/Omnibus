import api from './client';

/**
 * Whether this deployment takes online payments. `publishableKey` is Stripe's public key: it only
 * identifies the account to Stripe.js and grants no access on its own.
 */
export type PaymentConfig =
  | { enabled: false; provider: null; publishableKey: null }
  | { enabled: true; provider: 'stripe'; publishableKey: string };

export type PaymentStatus =
  | 'PENDING'
  | 'COMPLETED'
  | 'FAILED'
  | 'CANCELLED'
  | 'REFUNDED';

export type PaymentNextAction = 'CONFIRM_PAYMENT' | 'NONE';

export interface PaymentResponse {
  paymentToken: string;
  reservationId: number;
  amount: number;
  currency: string;
  status: PaymentStatus;
  nextAction: PaymentNextAction;
  createdAt: string;
  paidAt: string | null;
  /** Present while the provider waits for the customer to confirm the payment in the browser. */
  clientSecret: string | null;
}

export interface PaymentApiError {
  code?: string;
  message?: string;
}

const DEFAULT_PAYMENT_TIMEOUT_MS = 10_000;

export const paymentsApi = {
  config: async (): Promise<PaymentConfig> => {
    const response = await api.get<PaymentConfig>('/payments/config', {
      timeout: DEFAULT_PAYMENT_TIMEOUT_MS,
    });
    return response.data;
  },

  initiate: async (
    reservationId: number,
    paymentMethodId: string,
    timeoutMs = DEFAULT_PAYMENT_TIMEOUT_MS,
  ): Promise<PaymentResponse> => {
    const response = await api.post<PaymentResponse>(
      '/payments',
      { reservationId, paymentMethodId },
      { timeout: timeoutMs },
    );
    return response.data;
  },

  confirm: async (
    paymentToken: string,
    timeoutMs = DEFAULT_PAYMENT_TIMEOUT_MS,
  ): Promise<PaymentResponse> => {
    const response = await api.post<PaymentResponse>(
      '/payments/confirm',
      { paymentToken },
      { timeout: timeoutMs },
    );
    return response.data;
  },
};

export default paymentsApi;
