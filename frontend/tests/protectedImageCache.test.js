import test from 'node:test';
import assert from 'node:assert/strict';
import { createHash } from 'node:crypto';
import { loadModule, deferred } from './loadModule.js';

test('private photos survive remounts, never mix accounts, and clear at logout', async () => {
  const files = new Map([['file://private/protected-images-v2/legacy.jpg', 'expired-old-copy']]);
  let downloads = 0;
  class Directory {
    constructor(...parts) { this.uri = parts.map((part) => part.uri || part).join('/'); }
    create() {}
    list() { return [...files.keys()].filter((path) => path.startsWith(`${this.uri}/`)).map((path) => new File(path)); }
    get exists() { return [...files.keys()].some((path) => path.startsWith(`${this.uri}/`)); }
    delete() { for (const path of files.keys()) if (path.startsWith(`${this.uri}/`)) files.delete(path); }
  }
  class File {
    constructor(...parts) { this.uri = parts.map((part) => part.uri || part).join('/'); }
    get exists() { return files.has(this.uri); }
    delete() { files.delete(this.uri); }
    async move(destination) { files.set(destination.uri, files.get(this.uri)); files.delete(this.uri); }
    async copy(destination) { files.set(destination.uri, files.get(this.uri) || 'uploaded'); }
    static async downloadFileAsync(uri, destination, options) {
      downloads++;
      assert.match(options.headers.Authorization, /^Bearer /);
      files.set(destination.uri, uri);
      return destination;
    }
  }
  const cache = loadModule('../src/services/storage/protectedImageCache.js', {
    'expo-file-system': { Directory, File, Paths: { document: 'file://private', cache: 'file://cache' } },
    'expo-crypto': { CryptoDigestAlgorithm: { SHA256: 'SHA256' }, digestStringAsync: async (_, value) => createHash('sha256').update(value).digest('hex') },
    'react-native': { Platform: { OS: 'android' }, AppState: { addEventListener: () => ({ remove() {} }) } },
  });
  const uri = `https://example.test/api/meal-posts/7/image?expires=${Date.now()+60000}`;
  assert.equal(files.has('file://private/protected-images-v2/legacy.jpg'), false);
  const first = await cache.cachedProtectedImage(uri, 'Bearer member-a');
  assert.equal((await cache.cachedProtectedImage(uri, 'Bearer member-a')).uri, first.uri);
  assert.equal(downloads, 1);
  assert.notEqual((await cache.cachedProtectedImage(uri, 'Bearer member-b')).uri, first.uri);
  assert.equal(downloads, 2);
  await cache.clearProtectedImageCache();
  await cache.cachedProtectedImage(uri, 'Bearer member-a');
  assert.equal(downloads, 3);
});

test('a just-uploaded meal image is copied into its authenticated cache key', async () => {
  const files = new Map([['file://uploaded', 'photo']]);
  let downloads = 0;
  class Directory { constructor(...parts) { this.uri = parts.map((part) => part.uri || part).join('/'); } create() {} }
  class File {
    constructor(...parts) { this.uri = parts.map((part) => part.uri || part).join('/'); }
    get exists() { return files.has(this.uri); }
    async copy(to) { files.set(to.uri, files.get(this.uri)); }
    static async downloadFileAsync() { downloads++; throw Error('Should not download'); }
  }
  const cache = loadModule('../src/services/storage/protectedImageCache.js', {
    'expo-file-system': { Directory, File, Paths: { document: 'file://private', cache: 'file://cache' } },
    'expo-crypto': { CryptoDigestAlgorithm: { SHA256: 'SHA256' }, digestStringAsync: async (_, value) => createHash('sha256').update(value).digest('hex') },
    'react-native': { Platform: { OS: 'android' }, AppState: { addEventListener: () => ({ remove() {} }) } },
  });
  const remote = `https://example.test/api/meal-posts/8/image?expires=${Date.now()+60000}`;
  await cache.primeProtectedImageCache(remote, 'Bearer member-a', 'file://uploaded');
  const result = await cache.cachedProtectedImage(remote, 'Bearer member-a');
  assert.equal(files.get(result.uri), 'photo');
  assert.equal(downloads, 0);
});

test('unknown or expired legacy meal URLs cannot read native cache entries', async () => {
  let downloads = 0;
  class Directory { constructor(...parts) { this.uri = parts.map((part) => part?.uri || part).join('/'); } get exists() { return false; } create() {} }
  const cache = loadModule('../src/services/storage/protectedImageCache.js', {
    'expo-file-system': { Directory, File: class { static async downloadFileAsync() { downloads++; } }, Paths: { document: 'file://private', cache: 'file://cache' } },
    'expo-crypto': { CryptoDigestAlgorithm: { SHA256: 'SHA256' }, digestStringAsync: async (_, value) => createHash('sha256').update(value).digest('hex') },
    'react-native': { Platform: { OS: 'android' }, AppState: { addEventListener: () => ({ remove() {} }) } },
  });
  await assert.rejects(cache.cachedProtectedImage('https://example.test/api/meal-posts/9/image', 'Bearer a'), /expired/);
  await assert.rejects(cache.cachedProtectedImage(`https://example.test/api/meal-posts/9/image?expires=${Date.now()-1}`, 'Bearer a'), /expired/);
  assert.equal(downloads, 0);
});

test('native disk entries stay within byte and count limits and late downloads cannot survive logout', async () => {
  const files = new Map();
  let active = 0, peak = 0, gate = null;
  class Directory {
    constructor(...parts) { this.uri = parts.map((part) => part.uri || part).join('/'); }
    create() {}
    get exists() { return [...files.keys()].some((key) => key.startsWith(`${this.uri}/`)); }
    list() { return [...files.keys()].filter((key) => key.startsWith(`${this.uri}/`)).map((key) => new File(key)); }
    delete() { for (const key of files.keys()) if (key.startsWith(`${this.uri}/`)) files.delete(key); }
  }
  class File {
    constructor(...parts) { this.uri = parts.map((part) => part.uri || part).join('/'); }
    get exists() { return files.has(this.uri); }
    get size() { return files.get(this.uri)?.size || 0; }
    get modificationTime() { return files.get(this.uri)?.time || Date.now(); }
    delete() { files.delete(this.uri); }
    move(to) { files.set(to.uri, files.get(this.uri)); files.delete(this.uri); }
    static async downloadFileAsync(uri, destination) {
      active++; peak = Math.max(peak, active);
      if (gate) await gate.promise;
      files.set(destination.uri, { size: 2 * 1024 * 1024, time: Date.now() });
      active--;
      return destination;
    }
  }
  const cache = loadModule('../src/services/storage/protectedImageCache.js', {
    'expo-file-system': { Directory, File, Paths: { document: 'file://private', cache: 'file://cache' } },
    'expo-crypto': { CryptoDigestAlgorithm: { SHA256: 'SHA256' }, digestStringAsync: async (_, value) => createHash('sha256').update(value).digest('hex') },
    'react-native': { Platform: { OS: 'android' }, AppState: { addEventListener: () => ({ remove() {} }) } },
  });
  for (let id = 0; id < 110; id++) await cache.cachedProtectedImage(`https://example.test/api/profile/photo?v=${id}`, 'Bearer a');
  assert.ok(files.size <= 96);
  assert.ok([...files.values()].reduce((total, file) => total + file.size, 0) <= 32 * 1024 * 1024);
  gate = deferred();
  const pending = Promise.allSettled(Array.from({ length: 60 }, (_, id) => cache.cachedProtectedImage(`https://example.test/api/profile/photo?v=pending-${id}`, 'Bearer a')));
  await new Promise((resolve) => setImmediate(resolve));
  assert.equal(active, 3);
  await cache.clearProtectedImageCache();
  await assert.rejects(cache.cachedProtectedImage('https://example.test/api/profile/photo?v=new-session', 'Bearer b'), /busy/);
  gate.resolve();
  const results = await pending;
  assert.equal(peak, 3);
  assert.ok(results.every((result) => result.status === 'rejected'));
  assert.equal(files.size, 0);
  assert.ok((await cache.cachedProtectedImage('https://example.test/api/profile/photo?v=new-session', 'Bearer b')).uri);
});
