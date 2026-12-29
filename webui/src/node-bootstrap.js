'use strict';

// 启动一个 .js.md5 Node 点播源脚本（与 Android 端 node/bootstrap.js 行为一致）。
// 用法: node node-bootstrap.js <runtime.json>
// runtime.json: { script, dataDir, port, environment }

const fs = require('node:fs');
const path = require('node:path');

const configFile = process.argv[2];
if (!configFile) {
  console.error('missing runtime config path');
  process.exit(2);
}
const config = JSON.parse(fs.readFileSync(configFile, 'utf8'));

if (!Array.prototype.toSorted) {
  Object.defineProperty(Array.prototype, 'toSorted', {
    value(compareFn) { return Array.from(this).sort(compareFn); },
    configurable: true,
    writable: true,
  });
}
if (!Array.prototype.toReversed) {
  Object.defineProperty(Array.prototype, 'toReversed', {
    value() { return Array.from(this).reverse(); },
    configurable: true,
    writable: true,
  });
}
if (!Array.prototype.with) {
  Object.defineProperty(Array.prototype, 'with', {
    value(index, value) {
      const copy = Array.from(this);
      let target = Number(index);
      if (target < 0) target += copy.length;
      if (target < 0 || target >= copy.length) throw new RangeError('Invalid index');
      copy[target] = value;
      return copy;
    },
    configurable: true,
    writable: true,
  });
}

fs.mkdirSync(config.dataDir, { recursive: true });
process.chdir(config.dataDir);
Object.assign(process.env, config.environment || {});
process.env.HOST = '127.0.0.1';
process.env.PORT = String(config.port);
process.env.NODE_ENV = 'production';
process.argv[1] = path.resolve(config.script);
require(process.argv[1]);
