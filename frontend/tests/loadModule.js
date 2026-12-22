import { readFileSync } from 'node:fs';
import { createRequire } from 'node:module';
import { runInNewContext } from 'node:vm';
import assert from 'node:assert/strict';

const require = createRequire(import.meta.url);
const { transformSync } = require('@babel/core');

export function loadModule(path, dependencies, globals = {}) {
  const { code } = transformSync(readFileSync(new URL(path, import.meta.url), 'utf8'), {
    configFile: false, babelrc: false,
    plugins: [require.resolve('@babel/plugin-transform-react-jsx'), require.resolve('@babel/plugin-transform-modules-commonjs')],
  });
  const exports = {};
  runInNewContext(code, { exports, Date, URL, AbortController, FormData, setTimeout, clearTimeout, process: { env: {} },
    require: (name) => {
      if (name.endsWith('/LocalizedText') || name === './LocalizedText') {
        const LocalizedText = ({ children }) => children;
        const LocalizedTextInput = () => null;
        return { __esModule: true, default: LocalizedText, LocalizedText, LocalizedTextInput };
      }
      if (name.endsWith('/mealImageExpiry')) return loadModule('../src/utils/mealImageExpiry.js', {}, globals);
      if (name.endsWith('/cacheTags')) return loadModule('../src/services/api/cacheTags.js', {}, globals);
      if (name === './requestTransport') return loadModule('../src/services/api/requestTransport.js', dependencies, globals);
      assert.ok(name in dependencies, `Unexpected dependency: ${name}`); return dependencies[name];
    }, ...globals });
  return exports;
}

export const deferred = () => {
  let resolve, reject;
  const promise = new Promise((yes, no) => { resolve = yes; reject = no; });
  return { promise, resolve, reject };
};
