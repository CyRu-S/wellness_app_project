import { createApiClient } from './requestTransport';

// Web-only URL resolution. Android continues to use client.js and its Expo/LAN configuration.
export const API_URL = (process.env.EXPO_PUBLIC_WEB_API_URL || process.env.EXPO_PUBLIC_API_URL || (typeof window !== 'undefined' ? `${window.location.origin}/api` : '/api')).replace(/\/+$/, '');
const configuredTimeout = Number(process.env.EXPO_PUBLIC_API_TIMEOUT_MS);
const API_TIMEOUT_MS = Number.isFinite(configuredTimeout) && configuredTimeout > 0 ? configuredTimeout : 20000;

const client = createApiClient(API_URL, API_TIMEOUT_MS);
export const { request, refreshPageResponses, invalidateCachedResponses } = client;
