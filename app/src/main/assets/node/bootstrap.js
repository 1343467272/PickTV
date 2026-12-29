'use strict';

const fs = require('node:fs');
const path = require('node:path');

const config = JSON.parse(fs.readFileSync(process.argv[2], 'utf8'));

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

process.chdir(config.dataDir);
Object.assign(process.env, config.environment || {});
process.env.HOST = '127.0.0.1';
process.env.PORT = String(config.port);
process.env.NODE_ENV = 'production';
process.argv[1] = path.resolve(config.script);
require(process.argv[1]);
