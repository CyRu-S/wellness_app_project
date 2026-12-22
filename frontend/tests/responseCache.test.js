import test from 'node:test';
import assert from 'node:assert/strict';
import { createHash } from 'node:crypto';
import { loadModule, deferred } from './loadModule.js';

function persistentHarness() {
  const disk = new Map();
  const makeCache = () => loadModule('../src/services/api/responseCache.js', {
    'expo-crypto': { CryptoDigestAlgorithm: { SHA256: 'SHA256' }, digestStringAsync: async (_, value) => createHash('sha256').update(value).digest('hex') },
    '../storage/encryptedStorage': {
      readEncryptedJson: async (key) => structuredClone(disk.get(key) || null),
      writeEncryptedJson: async (key, value) => { disk.set(key, structuredClone(value)); },
      removeEncryptedKey: async (key) => { disk.delete(key); },
      removeEncryptedPrefix: async (prefix) => { for (const key of disk.keys()) if (key.startsWith(prefix)) disk.delete(key); },
      clearEncryptedData: async () => { disk.clear(); },
    },
  });
  return { disk, makeCache };
}

test('water invalidates its dependent domains while plans, photos and unrelated in-flight reads stay cached on both platforms', async () => {
  for (const name of ['client.js', 'client.web.js']) {
    const { makeCache } = persistentHarness();
    const cache = makeCache();
    const calls = [];
    const plan = deferred();
    const client = loadModule(`../src/services/api/${name}`, {
      'react-native': { Platform: { OS: 'android' } }, 'expo-constants': { expoConfig: null }, './responseCache': cache,
    }, { fetch: async (url) => {
      const path = new URL(url, 'https://example.test').pathname.replace('/api', '');
      calls.push(path);
      if (path === '/plans/today') await plan.promise;
      return { ok: true, status: 200, text: async () => JSON.stringify({ path }) };
    } });
    const options = { headers: { Authorization: 'Bearer member' } };
    await client.request('/profile', options);
    await client.request('/meal-posts/timeline', options);
    await client.request('/dashboard', options);
    const pendingPlan = client.request('/plans/today', options);
    await client.request('/water', { ...options, method: 'POST' });
    assert.equal(client.request('/plans/today', options), pendingPlan);
    plan.resolve(); await pendingPlan;
    await client.request('/profile', options);
    await client.request('/meal-posts/timeline', options);
    await client.request('/plans/today', options);
    await client.request('/dashboard', options);
    assert.equal(calls.filter((path) => path === '/dashboard').length, 2);
    for (const path of ['/profile', '/meal-posts/timeline', '/plans/today']) assert.equal(calls.filter((item) => item === path).length, 1, path);
  }
});

test('persisted responses enforce entry and byte budgets across restarts and reject oversized entries', async () => {
  const { disk, makeCache } = persistentHarness();
  const cache = makeCache();
  for (let id = 0; id < 120; id++) await cache.saveCachedResponse(`/meal-posts/history?beforeId=${id}`, 'Bearer member', { id }, cache.cacheVersion('/meal-posts/history'));
  assert.equal(disk.size, 101, 'one manifest and at most 100 responses');
  assert.equal((await makeCache().readCachedResponse('/meal-posts/history?beforeId=0', 'Bearer member')).hit, false);
  for (let id = 0; id < 20; id++) await cache.saveCachedResponse(`/profile?version=${id}`, 'Bearer member', 'x'.repeat(100000), cache.cacheVersion('/profile'));
  const index = disk.get('mr-care.api-cache.v4:index');
  assert.ok(index.reduce((total, entry) => total + entry.bytes, 0) <= 4 * 1024 * 1024);
  await cache.saveCachedResponse('/profile/oversized', 'Bearer member', 'x'.repeat(200000), cache.cacheVersion('/profile'));
  assert.equal((await cache.readCachedResponse('/profile/oversized', 'Bearer member')).hit, false);
  await cache.invalidateCachedResponses(['profile']);
  const reopened = makeCache();
  assert.equal((await reopened.readCachedResponse('/profile?version=19', 'Bearer member')).hit, false);
});

test('a revoked response is evicted and a late read cannot repopulate an invalidated domain', async () => {
  const { makeCache } = persistentHarness();
  const cache = makeCache();
  const path = '/shared-members/12/today';
  const version = cache.cacheVersion(path);
  await cache.saveCachedResponse(path, 'Bearer member', { private: true }, version);
  await cache.invalidateCachedResponses(['access']);
  await cache.saveCachedResponse(path, 'Bearer member', { private: true }, version);
  assert.equal((await cache.readCachedResponse(path, 'Bearer member')).hit, false);
  await cache.saveCachedResponse(path, 'Bearer member', { private: true }, cache.cacheVersion(path));
  const client = loadModule('../src/services/api/client.web.js', { './responseCache': cache }, {
    fetch: async () => ({ ok: false, status: 403, json: async () => ({ message: 'Revoked' }) }),
  });
  await assert.rejects(client.request(path, { headers: { Authorization: 'Bearer member' }, cachePolicy: 'network-only' }), /Revoked/);
  assert.equal((await cache.readCachedResponse(path, 'Bearer member')).hit, false);
});

test('a fresh cached daily response becomes unavailable at Kolkata midnight', async () => {
  let now = Date.parse('2026-11-01T18:29:59Z');
  class Clock extends Date { static now() { return now; } }
  const disk = new Map();
  const cache = loadModule('../src/services/api/responseCache.js', {
    'expo-crypto': { CryptoDigestAlgorithm: { SHA256: 'SHA256' }, digestStringAsync: async (_, value) => value },
    '../storage/encryptedStorage': {
      readEncryptedJson: async (key) => disk.get(key),
      writeEncryptedJson: async (key, value) => disk.set(key, value),
      removeEncryptedKey: async (key) => { disk.delete(key); },
      removeEncryptedPrefix: async () => {}, clearEncryptedData: async () => {},
    },
  }, { Date: Clock });
  await cache.saveCachedResponse('/admin/attention', 'Bearer a', [{ id: 1 }], cache.cacheVersion());
  assert.equal((await cache.readCachedResponse('/admin/attention', 'Bearer a')).hit, true);
  now += 2000;
  assert.equal((await cache.readCachedResponse('/admin/attention', 'Bearer a')).hit, false);
});

test('the PWA shares simultaneous network-only reads and keeps page invalidation scoped', async () => {
  const read = deferred();
  let fetches = 0;
  const cache = { cacheVersion: () => 0, invalidateCachedResponses() {},
    readCachedResponse: async () => ({ hit: false }), saveCachedResponse: async () => {} };
  const client = loadModule('../src/services/api/client.web.js', { './responseCache': cache }, {
    fetch: async () => { fetches++; await read.promise; return { ok: true, status: 200, text: async () => '{"ok":true}' }; },
  });
  const options = { headers: { Authorization: 'Bearer a' }, cachePolicy: 'network-only' };
  const first = client.request('/admin/attention', options);
  client.refreshPageResponses(['/profile']);
  const second = client.request('/admin/attention', options);
  assert.equal(first, second);
  read.resolve();
  await Promise.all([first, second]);
  assert.equal(fetches, 1);
});

test('API responses survive a cold start, stay account-scoped, become stale, and clear on sign-out', async () => {
  const disk = new Map();
  let now = 1000000;
  class Clock extends Date { static now() { return now; } }
  const crypto = { CryptoDigestAlgorithm: { SHA256: 'SHA256' }, digestStringAsync: async (_, value) => createHash('sha256').update(value).digest('hex') };
  const makeCache = () => loadModule('../src/services/api/responseCache.js', {
    'expo-crypto': crypto,
    '../storage/encryptedStorage': {
      readEncryptedJson: async (key) => JSON.parse(disk.get(key) || 'null'),
      writeEncryptedJson: async (key, value) => { disk.set(key, JSON.stringify(value)); },
      removeEncryptedKey: async (key) => { disk.delete(key); },
      removeEncryptedPrefix: async (prefix) => { [...disk.keys()].filter((key) => key.startsWith(prefix)).forEach((key) => disk.delete(key)); },
      clearEncryptedData: async () => { disk.clear(); },
    },
  }, { Date: Clock });

  const first = makeCache();
  const version = first.cacheVersion();
  await first.saveCachedResponse('/dashboard', 'Bearer member-a', { count: 3 }, version);
  assert.equal((await first.readCachedResponse('/dashboard', 'Bearer member-a')).value.count, 3);
  assert.equal((await first.readCachedResponse('/dashboard', 'Bearer member-b')).hit, false);
  assert.ok([...disk.keys()].every((key) => !key.includes('member-a')), 'JWT must never appear in a storage key');

  const reopened = makeCache();
  assert.equal((await reopened.readCachedResponse('/dashboard', 'Bearer member-a')).value.count, 3);
  now += 60001;
  assert.equal((await reopened.readCachedResponse('/dashboard', 'Bearer member-a')).stale, true);
  await reopened.saveCachedResponse('/profile', 'Bearer member-a', { name: 'Member A' }, reopened.cacheVersion());
  await reopened.clearCachedResponses();
  assert.equal(disk.size, 0);
  assert.equal((await reopened.readCachedResponse('/profile', 'Bearer member-a')).hit, false);
});

test('a timed-out GET retains stale read-only data, but a failed write is never retried or reported as saved', async () => {
  let fetches = 0;
  let invalidations = 0;
  const client = loadModule('../src/services/api/client.js', {
    'react-native': { Platform: { OS: 'android' } },
    'expo-constants': { expoConfig: null },
    './responseCache': {
      cacheVersion: () => 0,
      invalidateCachedResponses: async () => { invalidations += 1; },
      readCachedResponse: async () => ({ hit: true, stale: true, value: { meals: ['cached'] } }),
      saveCachedResponse: async () => {},
    },
  }, { fetch: async () => { fetches += 1; throw new TypeError('Network unavailable'); } });
  assert.deepEqual(client.API_URL, 'http://10.0.2.2:8080/api');
  assert.equal((await client.request('/meals', { headers: { Authorization: 'Bearer jwt' } })).meals[0], 'cached');
  assert.equal(fetches, 1);
  await assert.rejects(client.request('/meals', { method: 'POST', headers: { Authorization: 'Bearer jwt' }, body: '{}' }), TypeError);
  assert.equal(fetches, 2, 'writes must not be replayed after an uncertain failure');
  const afterWrite = invalidations;
  await assert.rejects(client.request('/meals/analyze', { method: 'POST', timeoutMs: 60000 }), TypeError);
  assert.equal(fetches, 3);
  assert.equal(invalidations, afterWrite, 'analysis must not discard otherwise valid dashboard data');
});


test('pull-to-refresh fetches only selected paths, updates the cache, and reports offline errors', async () => {
  const calls = [];
  const saved = [];
  let offline = false;
  const cache = new Map([['/dashboard', { count: 1 }], ['/profile', { name: 'Cached' }]]);
  const client = loadModule('../src/services/api/client.js', {
    'react-native': { Platform: { OS: 'android' } },
    'expo-constants': { expoConfig: null },
    './responseCache': {
      cacheVersion: () => 0,
      invalidateCachedResponses: async () => {},
      readCachedResponse: async (path) => ({ hit: cache.has(path), stale: false, value: cache.get(path) }),
      saveCachedResponse: async (path, authorization, value) => { saved.push(path); cache.set(path, value); },
    },
  }, { fetch: async (url) => {
    calls.push(url);
    if (offline) throw new TypeError('Offline');
    return { ok: true, status: 200, text: async () => JSON.stringify({ count: 2 }) };
  } });
  const options = { headers: { Authorization: 'Bearer jwt' } };
  assert.equal((await client.request('/dashboard', options)).count, 1);
  client.refreshPageResponses(['/dashboard']);
  assert.equal((await client.request('/dashboard', options)).count, 2);
  assert.equal((await client.request('/profile', options)).name, 'Cached');
  assert.equal(calls.length, 1);
  assert.deepEqual(saved, ['/dashboard']);
  client.refreshPageResponses(['/dashboard']); offline = true;
  await assert.rejects(client.request('/dashboard', options), /Offline/);
  assert.equal(cache.get('/dashboard').count, 2, 'failed refresh retains previously displayed data');
});

test('presence heartbeats leave cached pages intact', async () => {
  let invalidations = 0;
  const client = loadModule('../src/services/api/client.js', {
    'react-native': { Platform: { OS: 'android' } },
    'expo-constants': { expoConfig: null },
    './responseCache': {
      cacheVersion: () => 0,
      invalidateCachedResponses: async () => { invalidations += 1; },
      readCachedResponse: async () => ({ hit: true, stale: false, value: { count: 3 } }),
      saveCachedResponse: async () => {},
    },
  }, { fetch: async () => ({ ok: true, status: 204 }) });
  await client.request('/presence', { method: 'POST', headers: { Authorization: 'Bearer jwt' } });
  assert.equal(invalidations, 0);
  assert.equal((await client.request('/dashboard', { headers: { Authorization: 'Bearer jwt' } })).count, 3);
});


test('simultaneous live reads share a request and another page refresh does not restart them', async () => {
  let fetches = 0;
  const pending = deferred();
  const client = loadModule('../src/services/api/client.js', {
    'react-native': { Platform: { OS: 'web' } },
    'expo-constants': { expoConfig: null },
    './responseCache': { cacheVersion: () => 0, invalidateCachedResponses: () => {},
      readCachedResponse: async () => ({ hit: false }), saveCachedResponse: async () => {} },
  }, { fetch: async () => { fetches++; return pending.promise; } });
  const options = { headers: { Authorization: 'Bearer jwt' }, cachePolicy: 'network-only' };
  const first = client.request('/admin/attention', options);
  client.refreshPageResponses(['/profile']);
  const second = client.request('/admin/attention', options);
  assert.equal(first, second);
  assert.equal(fetches, 1);
  pending.resolve({ ok: true, status: 200, text: async () => '[]' });
  await Promise.all([first, second]);
});

test('authorization failures never display a cached protected response', async () => {
  const client = loadModule('../src/services/api/client.js', {
    'react-native': { Platform: { OS: 'web' } },
    'expo-constants': { expoConfig: null },
    './responseCache': { cacheVersion: () => 0, invalidateCachedResponses: () => {},
      readCachedResponse: async () => ({ hit: true, stale: true, value: { private: true } }), saveCachedResponse: async () => {} },
  }, { fetch: async () => ({ ok: false, status: 403, json: async () => ({ message: 'Access revoked' }) }) });
  await assert.rejects(client.request('/shared-members/12/today', { headers: { Authorization: 'Bearer jwt' } }), /Access revoked/);
});
