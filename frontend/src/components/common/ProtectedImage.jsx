import React, { useEffect, useRef, useState } from 'react';
import { AppState, Image, Platform } from 'react-native';
import { cachedProtectedImage, expireProtectedImage } from '../../services/storage/protectedImageCache';
import { subscribeLiveUpdates } from '../../services/api/liveUpdates';
import { tagsOverlap } from '../../services/api/cacheTags';

import { cacheExpiry, imageExpired } from '../../utils/mealImageExpiry';

// Browser and native image loaders can handle authenticated URLs differently.
// Download private media ourselves so every platform uses the bearer token.
export default function ProtectedImage({ source, onError, ...props }) {
  const [resolved, setResolved] = useState(null);
  const onErrorRef = useRef(onError);
  useEffect(() => { onErrorRef.current = onError; }, [onError]);
  const uri = source?.uri;
  const authorization = source?.headers?.Authorization;
  const expiresAt = cacheExpiry(uri, source?.expiresAt);
  const [expiredSource, setExpiredSource] = useState(null);
  const expired = expiredSource?.uri === uri && expiredSource?.authorization === authorization && expiredSource?.expiresAt === expiresAt;
  const protectedRemote = !!authorization && /^https?:/i.test(uri || '');
  const revalidate = Boolean(source?.revalidate && protectedRemote);
  useEffect(() => {
    if (!protectedRemote && expiresAt == null) return undefined;
    const controller = new AbortController();
    let objectUrl;
    let requestId = 0;
    const expire = () => {
      setExpiredSource({ uri, authorization, expiresAt }); setResolved(null); controller.abort();
      if (objectUrl) { URL.revokeObjectURL(objectUrl); objectUrl = null; }
      if (protectedRemote) expireProtectedImage(uri, authorization, expiresAt).catch(() => {});
      onErrorRef.current?.({ nativeEvent: { error: 'Photo expired; meal history and nutrition are retained' } });
    };
    const check = () => { if (expiresAt === 0 || imageExpired(expiresAt)) expire(); };
    let timer;
    const schedule = () => {
      if (expiresAt == null || expiresAt === 0) return;
      timer = setTimeout(() => {
        check();
        if (!controller.signal.aborted) schedule();
      }, Math.min(2147483647, Math.max(0, expiresAt - Date.now())));
    };
    schedule();
    const download = async () => {
      const current = ++requestId;
      let timeout;
      const access = new AbortController();
      const cancel = () => access.abort();
      controller.signal.addEventListener('abort', cancel);
      try {
        if (revalidate) {
          setResolved(null);
          if (objectUrl) { URL.revokeObjectURL(objectUrl); objectUrl = null; }
          timeout = setTimeout(cancel, 20000);
          const response = await fetch(uri, { method: 'HEAD', headers: { Authorization: authorization }, signal: access.signal, cache: 'no-store' });
          if (!response.ok) throw new Error('Photo access is no longer available');
        }
        if (controller.signal.aborted || current !== requestId) return;
        const image = await cachedProtectedImage(uri, authorization, expiresAt);
        if (controller.signal.aborted || current !== requestId) {
          if (Platform.OS === 'web') URL.revokeObjectURL(image.uri);
          return;
        }
        if (Platform.OS === 'web') objectUrl = image.uri;
        setResolved({ sourceUri: uri, authorization, image });
      } catch (error) {
        if (!controller.signal.aborted && current === requestId) {
          setResolved(null);
          if (revalidate) await expireProtectedImage(uri, authorization, expiresAt).catch(() => {});
          onErrorRef.current?.({ nativeEvent: { error: error.message } });
        }
      } finally {
        clearTimeout(timeout);
        controller.signal.removeEventListener('abort', cancel);
      }
    };
    const foreground = () => {
      check();
      if (revalidate && !controller.signal.aborted) download();
    };
    const subscription = AppState.addEventListener('change', (state) => { if (state === 'active') foreground(); });
    const visibility = () => { if (!document.hidden) foreground(); };
    if (typeof document !== 'undefined') document.addEventListener('visibilitychange', visibility);
    const unsubscribe = revalidate ? subscribeLiveUpdates(authorization.slice(7), (tags) => {
      if (tagsOverlap(tags, ['access', 'history']) && !controller.signal.aborted) download();
    }) : null;
    if (protectedRemote) download();
    return () => {
      controller.abort();
      clearTimeout(timer); subscription.remove();
      unsubscribe?.();
      if (typeof document !== 'undefined') document.removeEventListener('visibilitychange', visibility);
      if (objectUrl) URL.revokeObjectURL(objectUrl);
    };
  }, [uri, authorization, protectedRemote, expiresAt, revalidate]);
  const resolvedSource = resolved?.sourceUri === uri && resolved?.authorization === authorization ? resolved.image : null;
  return <Image key={uri} {...props} source={expired || expiresAt === 0 || imageExpired(expiresAt) ? null : protectedRemote ? resolvedSource : source} onError={onError} />;
}
