import { Platform } from 'react-native';
import Constants from 'expo-constants';
import { createApiClient } from './requestTransport';

const getExpoHost = () => {
  const hostUri = Constants.expoConfig?.hostUri;
  if (!hostUri) return null;

  try {
    return new URL(hostUri.includes('://') ? hostUri : `http://${hostUri}`).hostname;
  } catch {
    return null;
  }
};

const getNativeApiUrl = () => {
  // An explicit value is still useful for production builds. During local Expo
  // development, the Metro host follows the computer's current LAN address.
  if (process.env.EXPO_PUBLIC_MOBILE_API_URL) return process.env.EXPO_PUBLIC_MOBILE_API_URL;
  const configured = Constants.expoConfig?.extra?.apiUrl || process.env.EXPO_PUBLIC_API_URL;
  if (configured?.startsWith('https://')) return configured;

  const expoHost = getExpoHost();
  if (expoHost) {
    const port = process.env.EXPO_PUBLIC_API_PORT || '8080';
    return `http://${expoHost}:${port}/api`;
  }

  return configured || 'http://10.0.2.2:8080/api';
};

export const API_URL = (Platform.OS === 'web'
  ? process.env.EXPO_PUBLIC_WEB_API_URL || process.env.EXPO_PUBLIC_API_URL || 'http://localhost:8080/api'
  : getNativeApiUrl()).replace(/\/+$/, '');
const configuredTimeout = Number(process.env.EXPO_PUBLIC_API_TIMEOUT_MS);
const API_TIMEOUT_MS = Number.isFinite(configuredTimeout) && configuredTimeout > 0 ? configuredTimeout : 20000;

const client = createApiClient(API_URL, API_TIMEOUT_MS);
export const { request, refreshPageResponses, invalidateCachedResponses } = client;
