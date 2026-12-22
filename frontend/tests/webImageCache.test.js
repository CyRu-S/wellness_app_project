import test from 'node:test';
import assert from 'node:assert/strict';
import { createHash } from 'node:crypto';
import { loadModule, deferred } from './loadModule.js';

const crypto = { CryptoDigestAlgorithm: { SHA256: 'SHA256' }, digestStringAsync: async (_, value) => createHash('sha256').update(value).digest('hex') };

test('web photos share downloads across remounts, isolate accounts, and clear at logout', async () => {
  let downloads = 0, urls = 0;
  const cache = loadModule('../src/services/storage/protectedImageCache.web.js', { 'expo-crypto': crypto }, {
    URL: { createObjectURL: () => `blob:${++urls}` },
    fetch: async () => { downloads++; return { ok: true, blob: async () => ({ size: 2000 }) }; },
  });
  const uri = 'https://example.test/api/profile/photo?v=one';
  const copies = await Promise.all([cache.cachedProtectedImage(uri, 'Bearer a'), cache.cachedProtectedImage(uri, 'Bearer a')]);
  assert.equal(downloads, 1);
  assert.notEqual(copies[0].uri, copies[1].uri, 'each mounted image owns its object URL');
  await cache.cachedProtectedImage(uri, 'Bearer a');
  assert.equal(downloads, 1);
  await cache.cachedProtectedImage(uri, 'Bearer b');
  assert.equal(downloads, 2);
  await cache.clearProtectedImageCache();
  await cache.cachedProtectedImage(uri, 'Bearer a');
  assert.equal(downloads, 3);
});

test('web photo downloads queue at three and old account downloads cannot refill a cleared cache', async () => {
  const reads = [], jobs = [];
  const cache = loadModule('../src/services/storage/protectedImageCache.web.js', { 'expo-crypto': crypto }, {
    URL: { createObjectURL: () => 'blob:test' },
    fetch: async () => { const work = deferred(); reads.push(work); await work.promise; return { ok: true, blob: async () => ({ size: 100 }) }; },
  });
  for (let i = 0; i < 5; i++) jobs.push(cache.cachedProtectedImage(`https://example.test/${i}`, 'Bearer a').catch((error) => error));
  await new Promise((resolve) => setTimeout(resolve, 10));
  assert.equal(reads.length, 3);
  await cache.clearProtectedImageCache();
  reads.forEach((read) => read.resolve());
  const results = await Promise.all(jobs);
  assert.ok(results.every((result) => result.message === 'Image cache was cleared'));
  assert.equal(reads.length, 3, 'queued downloads from an old account never reach the network');
});

test('web meal images expire at the deadline while profile photos remain available', async () => {
  let now = 2000000000000, downloads = 0;
  class FakeDate extends Date { static now() { return now; } }
  const cache = loadModule('../src/services/storage/protectedImageCache.web.js', { 'expo-crypto': crypto }, {
    Date: FakeDate, URL: { createObjectURL: () => 'blob:test' },
    fetch: async () => { downloads++; return { ok: true, blob: async () => ({ size: 100 }) }; },
  });
  const meal = `https://example.test/api/meal-posts/9/image?expires=${now+1000}`;
  await cache.cachedProtectedImage(meal, 'Bearer a');
  now += 1000;
  await assert.rejects(cache.cachedProtectedImage(meal, 'Bearer a'), /expired/);
  await assert.rejects(cache.cachedProtectedImage('https://example.test/api/meal-posts/9/image', 'Bearer a'), /expired/);
  await cache.cachedProtectedImage('https://example.test/api/profile/photo?v=one', 'Bearer a');
  assert.equal(downloads, 2);
});
