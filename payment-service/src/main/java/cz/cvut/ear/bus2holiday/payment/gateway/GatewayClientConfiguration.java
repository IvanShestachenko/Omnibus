package cz.cvut.ear.bus2holiday.payment.gateway;

/**
 * Public, browser-safe settings for the configured provider. The publishable key identifies the
 * provider account to Stripe.js and grants no access on its own.
 */
public record GatewayClientConfiguration(String provider, String publishableKey) {}
