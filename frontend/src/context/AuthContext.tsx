import React, {
  createContext,
  useCallback,
  useContext,
  useEffect,
  useRef,
  useState,
  type ReactNode,
} from 'react';
import { authApi, type AuthResponse } from '../api/auth';
import { usersApi } from '../api/users';

interface User {
  id: number;
  email: string;
  firstName: string;
  lastName: string;
  role: string;
  phone?: string;
  preferredCurrency?: string;
  country?: string;
  avatarData?: string;
}

interface AuthContextType {
  user: User | null;
  token: string | null;
  isAuthenticated: boolean;
  isLoading: boolean;
  login: (email: string, password: string) => Promise<void>;
  register: (
    email: string,
    password: string,
    firstName: string,
    lastName: string,
    phone?: string,
    preferredCurrency?: string,
    country?: string,
    avatarData?: string
  ) => Promise<void>;
  logout: () => void;
  updateUser: (userData: User) => void;
}

const AuthContext = createContext<AuthContextType | undefined>(undefined);

const isTokenExpired = (token: string): boolean => {
  try {
    const parts = token.split('.');
    if (parts.length !== 3) return true;
    const base64 = parts[1].replace(/-/g, '+').replace(/_/g, '/');
    const jsonPayload = decodeURIComponent(
      window.atob(base64)
        .split('')
        .map((c) => '%' + ('00' + c.charCodeAt(0).toString(16)).slice(-2))
        .join('')
    );
    const payload = JSON.parse(jsonPayload);
    return payload.exp ? payload.exp * 1000 < Date.now() : true;
  } catch {
    return true;
  }
};

export const AuthProvider: React.FC<{ children: ReactNode }> = ({ children }) => {
  const [token, setToken] = useState<string | null>(() => {
    const storedToken = localStorage.getItem('token');
    if (storedToken) {
      if (isTokenExpired(storedToken)) {
        localStorage.removeItem('token');
        localStorage.removeItem('user');
        return null;
      }
      return storedToken;
    }
    return null;
  });
  const [user, setUser] = useState<User | null>(null);
  const [isLoading, setIsLoading] = useState(true);
  const validationVersionRef = useRef(0);

  const clearSession = useCallback(() => {
    validationVersionRef.current += 1;
    setToken(null);
    setUser(null);
    setIsLoading(false);
    localStorage.removeItem('token');
    localStorage.removeItem('user');
  }, []);

  const validateSession = useCallback(async (candidateToken: string | null) => {
    const validationVersion = ++validationVersionRef.current;

    if (!candidateToken || isTokenExpired(candidateToken)) {
      if (validationVersion === validationVersionRef.current) {
        setToken(null);
        setUser(null);
        setIsLoading(false);
        localStorage.removeItem('token');
        localStorage.removeItem('user');
      }
      return;
    }

    setToken(candidateToken);
    setUser(null);
    setIsLoading(true);

    try {
      const currentUser = await usersApi.getCurrentUser();
      if (validationVersion !== validationVersionRef.current) return;

      setUser(currentUser);
      setIsLoading(false);
      localStorage.setItem('user', JSON.stringify(currentUser));
    } catch {
      if (validationVersion !== validationVersionRef.current) return;

      setToken(null);
      setUser(null);
      setIsLoading(false);
      localStorage.removeItem('token');
      localStorage.removeItem('user');
    }
  }, []);

  // Validate persisted sessions against the backend and keep browser tabs in sync.
  useEffect(() => {
    const validationTimer = window.setTimeout(() => {
      void validateSession(localStorage.getItem('token'));
    }, 0);

    const handleStorageChange = (e: StorageEvent) => {
      if (e.key !== 'token') return;

      if (e.newValue) {
        void validateSession(e.newValue);
      } else {
        clearSession();
      }
    };
    const handleUnauthorizedLogout = () => clearSession();

    window.addEventListener('storage', handleStorageChange);
    window.addEventListener('unauthorized-logout', handleUnauthorizedLogout);
    return () => {
      window.clearTimeout(validationTimer);
      window.removeEventListener('storage', handleStorageChange);
      window.removeEventListener('unauthorized-logout', handleUnauthorizedLogout);
    };
  }, [clearSession, validateSession]);

  const login = async (email: string, password: string) => {
    const response: AuthResponse = await authApi.login({ email, password });

    validationVersionRef.current += 1;
    setToken(response.accessToken);
    setUser(response.user);
    setIsLoading(false);

    localStorage.setItem('token', response.accessToken);
    localStorage.setItem('user', JSON.stringify(response.user));
  };

  const register = async (
    email: string,
    password: string,
    firstName: string,
    lastName: string,
    phone?: string,
    preferredCurrency?: string,
    country?: string,
    avatarData?: string
  ) => {
    const response: AuthResponse = await authApi.register({
      email,
      password,
      firstName,
      lastName,
      phone,
      preferredCurrency,
      country,
      avatarData,
    });

    validationVersionRef.current += 1;
    setToken(response.accessToken);
    setUser(response.user);
    setIsLoading(false);

    localStorage.setItem('token', response.accessToken);
    localStorage.setItem('user', JSON.stringify(response.user));
  };

  const logout = () => clearSession();

  const updateUser = (userData: User) => {
    setUser(userData);
    localStorage.setItem('user', JSON.stringify(userData));
  };

  return (
    <AuthContext.Provider
      value={{
        user,
        token,
        isAuthenticated: Boolean(token && user),
        isLoading,
        login,
        register,
        logout,
        updateUser,
      }}
    >
      {children}
    </AuthContext.Provider>
  );
};

// eslint-disable-next-line react-refresh/only-export-components
export const useAuth = () => {
  const context = useContext(AuthContext);
  if (context === undefined) {
    throw new Error('useAuth must be used within an AuthProvider');
  }
  return context;
};

export default AuthContext;
