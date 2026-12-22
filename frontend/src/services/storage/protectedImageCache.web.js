import { cacheExpiry, requireUnexpiredImage } from '../../utils/mealImageExpiry';
import * as Crypto from 'expo-crypto';

// Each component owns its object URL; cache blobs across page changes, with a
// strict memory budget and account-specific keys. Logout clears private media.
const blobs = new Map();
const expiries = new Map();
function pruneExpiredBlobs() {
  for (const [key, expiry] of expiries) if (expiry != null && Date.now() >= expiry) {
    retainedBytes -= blobs.get(key)?.size || 0; blobs.delete(key); expiries.delete(key);
  }
}
const pending = new Map();
const controllers = new Set();
const waiting = [];
const MAX_BYTES = 16 * 1024 * 1024;
let retainedBytes = 0;
let generation = 0;
let active = 0;
let outstandingDownloads = 0;

async function download(uri, authorization, started) {
  if (active >= 3) await new Promise((resolve) => waiting.push(resolve));
  else active += 1;
  const controller = new AbortController();
  controllers.add(controller);
  const timer = setTimeout(() => controller.abort(), 20000);
  try {
    if (started !== generation) throw new Error('Image cache was cleared');
    const response = await fetch(uri, { headers: { Authorization: authorization }, signal: controller.signal });
    if (!response.ok) throw new Error('Photo unavailable');
    return await response.blob();
  } finally {
    clearTimeout(timer); controllers.delete(controller);
    const next = waiting.shift();
    if (next) next(); else active -= 1;
  }
}

export async function cachedProtectedImage(uri, authorization, expiresAt) {
  pruneExpiredBlobs();
  requireUnexpiredImage(uri, expiresAt);
  const started = generation;
  const key = await Crypto.digestStringAsync(Crypto.CryptoDigestAlgorithm.SHA256, `${authorization}\n${uri}`);
  if (started !== generation) throw new Error('Image cache was cleared');
  let blob = blobs.get(key);
  if (blob) { blobs.delete(key); blobs.set(key, blob); }
  else {
    if (!pending.has(key)) {
      if (outstandingDownloads >= 48) throw new Error('Photo downloads are busy');
      outstandingDownloads += 1;
      const work = download(uri, authorization, started).then((value) => {
        requireUnexpiredImage(uri, expiresAt);
        if (started !== generation) throw new Error('Image cache was cleared');
        if (value.size <= MAX_BYTES) {
          while (blobs.size && (blobs.size >= 48 || retainedBytes + value.size > MAX_BYTES)) {
            const oldest = blobs.keys().next().value;
            retainedBytes -= blobs.get(oldest).size; blobs.delete(oldest); expiries.delete(oldest);
          }
          blobs.set(key, value); expiries.set(key, cacheExpiry(uri, expiresAt)); retainedBytes += value.size;
        }
        return value;
      }).finally(() => {
        outstandingDownloads -= 1;
        if (pending.get(key) === work) pending.delete(key);
      });
      pending.set(key, work);
    }
    blob = await pending.get(key);
  }
  if (started !== generation) throw new Error('Image cache was cleared');
  requireUnexpiredImage(uri, expiresAt);
  return { uri: URL.createObjectURL(blob) };
}

export async function primeProtectedImageCache() {}
export async function clearProtectedImageCache() {
  generation += 1;
  blobs.clear(); expiries.clear(); pending.clear(); retainedBytes = 0;
  controllers.forEach((controller) => controller.abort());
}

export async function expireProtectedImage(uri, authorization) {
  const key = await Crypto.digestStringAsync(Crypto.CryptoDigestAlgorithm.SHA256, `${authorization}\n${uri}`);
  const blob = blobs.get(key);
  if (blob) { retainedBytes -= blob.size; blobs.delete(key); expiries.delete(key); }
}
