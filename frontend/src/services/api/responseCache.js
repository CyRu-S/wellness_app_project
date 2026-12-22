import * as Crypto from 'expo-crypto';
import { clearEncryptedData, readEncryptedJson, removeEncryptedKey, removeEncryptedPrefix, writeEncryptedJson } from '../storage/encryptedStorage';
import { responseTags, tagsOverlap } from './cacheTags';

const PREFIX = 'mr-care.api-cache.v4:';
const INDEX = `${PREFIX}index`;
const MAX_ENTRIES = 100;
const MAX_BYTES = 4 * 1024 * 1024;
const MAX_ENTRY_BYTES = 512 * 1024;
const memory = new Map();
const tokenHashes = new Map();
const tagVersions = new Map();
let generation = 0;
let index;
let storageWork = Promise.resolve();
const dayFormatter = new Intl.DateTimeFormat('en-CA', { timeZone: 'Asia/Kolkata' });
const appDay = () => dayFormatter.format(new Date(Date.now()));
const lifetime = (path) => path.startsWith('/admin/') || path.startsWith('/shared-members') || path.startsWith('/notifications') ? 30000 : 60000;

function serialized(operation) {
  const next = storageWork.then(operation, operation);
  storageWork = next.catch(() => {});
  return next;
}

async function loadIndex() {
  if (index) return;
  const saved = await readEncryptedJson(INDEX);
  index = Array.isArray(saved) ? saved.filter((entry) => entry.key?.startsWith(PREFIX)
    && entry.key !== INDEX && Array.isArray(entry.tags) && Number.isFinite(entry.bytes)) : [];
  await removeEncryptedPrefix('mr-care.api-cache.v2:');
  await removeEncryptedPrefix('mr-care.api-cache.v3:');
  await prune();
}

async function remove(entry) {
  memory.delete(entry.key);
  index = index.filter((item) => item.key !== entry.key);
  await removeEncryptedKey(entry.key);
}

async function prune() {
  const today = appDay();
  for (const entry of [...index]) if (entry.day !== today) await remove(entry);
  let bytes = index.reduce((total, entry) => total + entry.bytes, 0);
  while (index.length > MAX_ENTRIES || bytes > MAX_BYTES) {
    const oldest = index[0];
    bytes -= oldest.bytes;
    await remove(oldest);
  }
  await writeEncryptedJson(INDEX, index);
}

async function keyFor(path, authorization) {
  if (!authorization?.startsWith('Bearer ')) return null;
  const token = authorization.slice(7);
  let hash = tokenHashes.get(token);
  if (!hash) {
    hash = await Crypto.digestStringAsync(Crypto.CryptoDigestAlgorithm.SHA256, token);
    tokenHashes.set(token, hash);
    if (tokenHashes.size > 2) tokenHashes.delete(tokenHashes.keys().next().value);
  }
  return `${PREFIX}${hash}:${encodeURIComponent(path)}`;
}

export function cacheVersion(path) {
  return generation + (path ? responseTags(path).reduce((total, tag) => total + (tagVersions.get(tag) || 0), 0) : 0);
}

export async function readCachedResponse(path, authorization) {
  const started = cacheVersion(path);
  try {
    const key = await keyFor(path, authorization);
    if (!key) return { hit: false };
    return await serialized(async () => {
      await loadIndex();
      if (started !== cacheVersion(path)) return { hit: false };
      const position = index.findIndex((entry) => entry.key === key);
      if (position < 0) return { hit: false };
      const metadata = index[position];
      const entry = memory.get(key) || await readEncryptedJson(key);
      if (!entry || entry.appDay !== appDay()) {
        await remove(metadata);
        await writeEncryptedJson(INDEX, index);
        return { hit: false };
      }
      index.splice(position, 1);
      index.push(metadata);
      memory.set(key, entry);
      return { hit: true, value: entry.value, stale: entry.expiresAt <= Date.now() };
    });
  } catch { return { hit: false }; }
}

export async function saveCachedResponse(path, authorization, value, version) {
  try {
    const key = await keyFor(path, authorization);
    if (!key || version !== cacheVersion(path)) return;
    const entry = { appDay: appDay(), expiresAt: Date.now() + lifetime(path), value };
    // Three bytes per code unit bounds the UTF-8 JSON payload, including Indic text.
    const bytes = JSON.stringify(entry).length * 3;
    if (bytes > MAX_ENTRY_BYTES) return;
    await serialized(async () => {
      await loadIndex();
      if (version !== cacheVersion(path)) return;
      index = index.filter((item) => item.key !== key);
      index.push({ key, tags: responseTags(path), bytes, day: entry.appDay });
      // Reserve the bounded manifest entry first. An interrupted write can leave
      // a missing value, which readCachedResponse removes on its next access.
      await prune();
      await writeEncryptedJson(key, entry);
      memory.set(key, entry);
    });
  } catch { /* A cache failure must preserve normal API behavior. */ }
}

export function invalidateCachedResponses(tags = null) {
  if (tags) tags.forEach((tag) => tagVersions.set(tag, (tagVersions.get(tag) || 0) + 1));
  else { generation += 1; memory.clear(); }
  return serialized(async () => {
    await loadIndex();
    for (const entry of [...index]) if (tagsOverlap(tags, entry.tags)) await remove(entry);
    await writeEncryptedJson(INDEX, index);
  }).catch(() => {});
}

export async function clearCachedResponses() {
  tokenHashes.clear();
  await invalidateCachedResponses();
  await serialized(async () => { await clearEncryptedData(); index = []; });
}
