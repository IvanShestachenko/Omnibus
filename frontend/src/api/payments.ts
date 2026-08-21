import api from './client';

export const MOCK_PAYMENT_METHODS = {
  success: 'pm_mock_success',
  decline: 'pm_mock_decline',
  timeout: 'pm_mock_timeout',
} as const;

export type MockPaymentScenario = keyof typeof MOCK_PAYMENT_METHODS;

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
}

export interface PaymentApiError {
  code?: string;
  message?: string;
}

const DEFAULT_PAYMENT_TIMEOUT_MS = 10_000;

export const paymentsApi = {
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
