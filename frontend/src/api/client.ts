import axios from 'axios';

const configuredApiBaseUrl = import.meta.env.VITE_API_BASE_URL?.trim();
const API_BASE_URL =
  configuredApiBaseUrl || (import.meta.env.DEV ? 'http://localhost:8080/api' : '');

if (!API_BASE_URL) {
  throw new Error('VITE_API_BASE_URL is required for production builds');
}

export const api = axios.create({
  baseURL: API_BASE_URL,
  headers: {
    'Content-Type': 'application/json',
  },
});

// Request interceptor to add JWT token
api.interceptors.request.use(
  (config) => {
    const token = localStorage.getItem('token');
    if (token) {
      config.headers.Authorization = `Bearer ${token}`;
    }
    return config;
  },
  (error) => {
    return Promise.reject(error);
  }
);

// Response interceptor for handling errors
api.interceptors.response.use(
  (response) => response,
  (error) => {
    if (error.response?.status === 401) {
      // Don't clear auth on login attempts — 401 there means wrong password
      const url = error.config?.url || '';
      if (!url.includes('/auth/login')) {
        const currentToken = localStorage.getItem('token');
        const requestAuthorization =
          error.config?.headers?.Authorization ??
          error.config?.headers?.get?.('Authorization');
        const requestUsedCurrentToken =
          currentToken !== null &&
          String(requestAuthorization) === `Bearer ${currentToken}`;

        // A late 401 from an older request must not clear a session established afterwards.
        if (currentToken === null || requestUsedCurrentToken) {
          localStorage.removeItem('token');
          localStorage.removeItem('user');
          window.dispatchEvent(new Event('unauthorized-logout'));
        }
      }
    }
    return Promise.reject(error);
  }
);

export default api;
