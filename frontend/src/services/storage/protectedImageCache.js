import { cacheExpiry, requireUnexpiredImage } from '../../utils/mealImageExpiry';
import { Directory, File, Paths } from 'expo-file-system';
import * as Crypto from 'expo-crypto';
import { AppState, Platform } from 'react-native';

const folder = () => new Directory(Paths.cache, 'protected-images-v3');
let oldCacheRemoved = false;
function removeOldCache() {
  if (oldCacheRemoved) return;
  const old = new Directory(Paths.document, 'protected-images-v2');
  if (old.exists) old.delete();
  oldCacheRemoved = true;
}
const pending = new Map();
let generation = 0;
let downloadId = 0;
const activeParts = new Set();
const MAX_BYTES = 32 * 1024 * 1024;
const MAX_ENTRIES = 96;
const MAX_AGE_MS = 7 * 86400000;
const lastUsed = new Map();
const waiting = [];
let activeDownloads = 0;
let outstandingDownloads = 0;

function pruneExpiredFiles(keepUri) {
  try {
    removeOldCache();
    const directory = folder();
    if (!directory.exists) return;
    const retained = [];
    for (const file of directory.list()) {
      if (file.uri.endsWith('.part') && !activeParts.has(file.uri) && file.exists) { file.delete(); continue; }
      const stamp = /-(\d+)\.jpg$/.exec(file.uri)?.[1];
      const modified = file.modificationTime || Date.now();
      if (file.uri !== keepUri && ((stamp && Date.now() >= Number(stamp)) || Date.now() - modified >= MAX_AGE_MS)) {
        if (file.exists) file.delete();
        lastUsed.delete(file.uri);
      }
      if (file.exists && file.uri.endsWith('.jpg')) retained.push({ file, bytes: file.size || 0, used: lastUsed.get(file.uri) || modified });
    }
    retained.sort((left, right) => left.used - right.used);
    let bytes = retained.reduce((total, entry) => total + entry.bytes, 0);
    let count = retained.length;
    for (const entry of retained) {
      if (bytes <= MAX_BYTES && count <= MAX_ENTRIES) break;
      if (entry.file.uri === keepUri) continue;
      entry.file.delete(); lastUsed.delete(entry.file.uri);
      bytes -= entry.bytes; count -= 1;
    }
  } catch { /* Expired files are never served even when storage cleanup fails. */ }
}
AppState.addEventListener('change', (state) => { if (state === 'active') pruneExpiredFiles(); });
pruneExpiredFiles();

async function destination(uri, authorization, expiresAt) {
  removeOldCache();
  pruneExpiredFiles();
  const hash = await Crypto.digestStringAsync(Crypto.CryptoDigestAlgorithm.SHA256, `${authorization}\n${uri}`);
  const directory = folder();
  directory.create({ idempotent: true });
  // All client uploads are normalized to JPEG. A real image extension avoids
  // black/blank renders in iOS image decoders when loading from app storage.
  return new File(directory, `${hash}-${cacheExpiry(uri, expiresAt) ?? "profile"}.jpg`);
}

// A private, URL-versioned copy survives screen changes and app restarts.
export async function cachedProtectedImage(uri, authorization, expiresAt) {
  requireUnexpiredImage(uri, expiresAt);
  if (Platform.OS === 'web') throw new Error('Native cache only');
  const started = generation;
  const file = await destination(uri, authorization, expiresAt);
  if (started !== generation) throw new Error('Image cache was cleared');
  try { requireUnexpiredImage(uri, expiresAt); }
  catch (error) { if (file.exists) file.delete(); throw error; }
  if (file.exists) { lastUsed.set(file.uri, Date.now()); return { uri: file.uri }; }
  const key = file.uri;
  if (!pending.has(key)) {
    if (outstandingDownloads >= 48) throw new Error('Photo downloads are busy');
    outstandingDownloads += 1;
    const work = (async () => {
      if (activeDownloads >= 3) await new Promise((resolve) => waiting.push(resolve));
      else activeDownloads += 1;
      const temporary = new File(folder(), `${downloadId++}.part`);
      activeParts.add(temporary.uri);
      try {
        if (started !== generation) throw new Error('Image cache was cleared');
        const downloaded = await File.downloadFileAsync(uri, temporary, { headers: { Authorization: authorization } });
        if (started !== generation) throw new Error('Image cache was cleared');
        requireUnexpiredImage(uri, expiresAt);
        if (downloaded.size > MAX_BYTES) throw new Error('Photo exceeds the cache budget');
        if (!file.exists) await downloaded.move(file);
        else if (downloaded.exists) downloaded.delete();
        lastUsed.set(file.uri, Date.now());
        pruneExpiredFiles(file.uri);
        return { uri: file.uri };
      } finally {
        activeParts.delete(temporary.uri);
        if (temporary.exists) temporary.delete();
        const next = waiting.shift();
        if (next) next(); else activeDownloads -= 1;
      }
    })().finally(() => {
      outstandingDownloads -= 1;
      if (pending.get(key) === work) pending.delete(key);
    });
    pending.set(key, work);
  }
  return pending.get(key);
}

// The just-uploaded file is already on the phone; avoid its first network fetch.
export async function primeProtectedImageCache(uri, authorization, localUri, expiresAt) {
  if (Platform.OS === 'web' || !uri || !authorization || !/^(file|content):/i.test(localUri || '')) return;
  const started = generation;
  try {
    requireUnexpiredImage(uri, expiresAt);
    const file = await destination(uri, authorization, expiresAt);
    if (started !== generation || file.exists) return;
    await new File(localUri).copy(file);
    try { requireUnexpiredImage(uri, expiresAt); } catch (error) { if (file.exists) file.delete(); throw error; }
    if (started !== generation && file.exists) file.delete();
    if (file.exists && file.size > MAX_BYTES) file.delete();
    if (file.exists) { lastUsed.set(file.uri, Date.now()); pruneExpiredFiles(file.uri); }
  } catch { /* Upload succeeded; the image can still be fetched on first view. */ }
}

export async function clearProtectedImageCache() {
  generation += 1;
  pending.clear();
  lastUsed.clear();
  if (Platform.OS === 'web') return;
  try {
    removeOldCache();
    const directory = folder();
    if (directory.exists) directory.delete();
  } catch { /* An OS storage error must not block logout. */ }
}

export async function expireProtectedImage(uri, authorization, expiresAt) {
  const started = generation;
  try {
    const file = await destination(uri, authorization, expiresAt);
    if (started === generation && file.exists) file.delete();
  } catch { /* The expired image is no longer rendered, even if OS cleanup fails. */ }
}
