import { cacheVersion, invalidateCachedResponses, readCachedResponse, saveCachedResponse } from './responseCache';
import { mutationTags, responseTags } from './cacheTags';

export function createApiClient(API_URL, API_TIMEOUT_MS) {
  // Share simultaneous reads (focus + live sync). Authenticated GETs use a
  // short-lived, account-scoped disk cache; data-changing writes invalidate it.
  const inFlightReads = new Map();
  const freshPaths = new Set();
  const pathGenerations = new Map();
  let refreshGeneration = 0;

  // Invalidate only this page's reads. Keep other pages available offline.
  function refreshPageResponses(paths) {
    paths.forEach((path) => {
      if (pathGenerations.size >= 200 && !pathGenerations.has(path)) { refreshGeneration += 1; pathGenerations.clear(); freshPaths.clear(); }
      freshPaths.add(path);
      pathGenerations.set(path, (pathGenerations.get(path) || 0) + 1);
    });
  }


  function request(path, options = {}) {
    const method = (options.method || 'GET').toUpperCase();
    const isRead = method === 'GET';
    const tags = isRead ? [] : mutationTags(path);
    const mutatesData = !isRead && (tags === null || tags.length > 0);
    const forceFresh = isRead && freshPaths.has(path);
    const generation = cacheVersion(path);
    const refreshVersion = refreshGeneration;
    const pathGeneration = pathGenerations.get(path) || 0;
    const cacheable = isRead && !options.signal;
    const networkOnly = options.cachePolicy === 'network-only';
    if (mutatesData) invalidateCachedResponses(tags);
    if (cacheable) {
      const key = JSON.stringify([cacheVersion(path), refreshGeneration, pathGeneration, path, options.headers || {}, options.cachePolicy || 'default', options.timeoutMs || API_TIMEOUT_MS]);
      if (inFlightReads.has(key)) return inFlightReads.get(key);
      const promise = (async () => {
        const version = cacheVersion(path);
        const authorization = options.headers?.Authorization;
        const cached = networkOnly ? { hit: false } : await readCachedResponse(path, authorization);
        if (!forceFresh && version === cacheVersion(path) && cached.hit && (options.cachePolicy === 'stale-ok' || !cached.stale)) return cached.value;
        try {
          const value = await performRequest(path, { ...options, retry: !(cached.hit && !forceFresh) });
          if (refreshVersion === refreshGeneration && generation === cacheVersion(path) && pathGeneration === (pathGenerations.get(path) || 0)) {
            if (!networkOnly) await saveCachedResponse(path, authorization, value, version);
            freshPaths.delete(path);
          }
          return value;
        } catch (error) {
          if ([401, 403, 404].includes(error.status)) await invalidateCachedResponses(error.status === 401 ? null : responseTags(path));
          // Preserve already-fetched read-only data through a cold start or outage.
          // Mutations and explicit authentication checks never use this fallback.
          if (!options.signal?.aborted && error.name !== 'AbortError' && !forceFresh && cached.hit && version === cacheVersion(path) && (error.status === undefined || [429, 502, 503, 504].includes(error.status))) return cached.value;
          throw error;
        }
      })().finally(() => {
        if (inFlightReads.get(key) === promise) inFlightReads.delete(key);
      });
      inFlightReads.set(key, promise);
      return promise;
    }
    return performRequest(path, options).finally(() => {
      if (mutatesData) invalidateCachedResponses(tags);
    });
  }


  async function performRequest(path, options = {}) {
    const method = (options.method || 'GET').toUpperCase();
    const attempts = method === 'GET' && options.retry !== false ? 2 : 1;
    for (let attempt = 0; attempt < attempts; attempt += 1) {
      try { return await performOnce(path, options); }
      catch (error) {
        // A request that already spent its timeout must not repeat the same expensive read.
        const retryable = !error.message?.startsWith('Request timed out') && (error.name === 'TypeError'
          || [429, 502, 503, 504].includes(error.status));
        if (attempt + 1 >= attempts || !retryable || options.signal?.aborted) throw error;
        await new Promise((resolve) => setTimeout(resolve, 400));
      }
    }
    return null;
  }

  async function performOnce(path, options = {}) {
    const controller = new AbortController();
    const upstreamSignal = options.signal;
    const timeoutMs = Number.isFinite(options.timeoutMs) && options.timeoutMs > 0 ? options.timeoutMs : API_TIMEOUT_MS;
    let timedOut = false;
    const abortRequest = () => controller.abort();
    const timeoutId = setTimeout(() => {
      timedOut = true;
      controller.abort();
    }, timeoutMs);

    if (upstreamSignal?.aborted) abortRequest();
    else upstreamSignal?.addEventListener?.('abort', abortRequest);

    try {
      const isFormData = typeof FormData !== 'undefined' && options.body instanceof FormData;
      const fetchOptions = { ...options };
      delete fetchOptions.cachePolicy;
      delete fetchOptions.timeoutMs;
      delete fetchOptions.retry;
      const response = await fetch(`${API_URL}${path}`, {
        ...fetchOptions,
        signal: controller.signal,
        headers: { ...(isFormData ? {} : { 'Content-Type': 'application/json' }), ...options.headers },
      });
      if (!response.ok) {
        const payload = await response.json().catch(() => ({ message: 'Request failed' }));
        const error = new Error(payload.message || `Request failed (${response.status})`);
        error.status = response.status;
        throw error;
      }
      if (response.status === 204) return null;
      const body = await response.text();
      return body ? JSON.parse(body) : null;
    } catch (error) {
      if (timedOut) throw new Error(`Request timed out after ${timeoutMs / 1000} seconds`);
      throw error;
    } finally {
      clearTimeout(timeoutId);
      upstreamSignal?.removeEventListener?.('abort', abortRequest);
    }
  }

  return { request, refreshPageResponses, invalidateCachedResponses };
}
