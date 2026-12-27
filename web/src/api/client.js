import axios from 'axios';

const trimSlash = (value) => value.replace(/\/+$/, '');

/**
 * Resolve the REST + WebSocket endpoints.
 *
 * Priority:
 *   1. VITE_API_BASE_URL / VITE_WS_URL (explicit deployment config)
 *   2. Same-origin (when the SPA is served behind a TLS reverse proxy)
 *   3. host:8080 (local Vite dev server, backend on the same machine)
 */
const resolveEndpoints = () => {
  const configuredApi = import.meta.env.VITE_API_BASE_URL?.trim();
  const configuredWs = import.meta.env.VITE_WS_URL?.trim();
  const hasWindow = typeof window !== 'undefined';

  if (configuredApi && configuredWs) {
    return { apiBaseUrl: trimSlash(configuredApi), wsUrl: trimSlash(configuredWs) };
  }

  const origin = hasWindow ? window.location.origin : 'http://localhost:8080';
  const hostname = hasWindow && window.location.hostname ? window.location.hostname : 'localhost';
  const isTls = hasWindow && window.location.protocol === 'https:';

  const apiBaseUrl = configuredApi ? trimSlash(configuredApi) : (isTls ? `${origin}/api` : `http://${hostname}:8080/api`);
  const wsUrl = configuredWs
    ? trimSlash(configuredWs)
    : (isTls ? `${origin.replace(/^http/, 'ws')}/ws` : `ws://${hostname}:8080/ws`);

  return { apiBaseUrl, wsUrl };
};

export const { apiBaseUrl: API_BASE_URL, wsUrl: WS_URL } = resolveEndpoints();

export const TOKEN_KEY = 'meetmind_token';
export const USER_KEY = 'meetmind_user';

const api = axios.create({
  baseURL: API_BASE_URL,
  headers: {
    'Content-Type': 'application/json',
  },
});

api.interceptors.request.use(
  (config) => {
    const token = localStorage.getItem(TOKEN_KEY);
    if (token) {
      config.headers.Authorization = `Bearer ${token}`;
    }
    return config;
  },
  (error) => Promise.reject(error)
);

api.interceptors.response.use(
  (response) => response,
  (error) => {
    // 401 = missing/expired credentials. 403 = authenticated but not allowed,
    // which must NOT sign the user out.
    if (error.response?.status === 401) {
      localStorage.removeItem(TOKEN_KEY);
      localStorage.removeItem(USER_KEY);
      if (window.location.pathname !== '/login' && window.location.pathname !== '/register') {
        window.location.href = '/login';
      }
    }
    return Promise.reject(error);
  }
);

export default api;
