'use strict';

/*
 * PickTV local Node project runner.
 *
 * Ported from the embedded Node.js runtime of the PeekPro Android client
 * (assets/nodejs/run-bundle.cjs). It is the default entry used by the service
 * manager and turns a plain local Node project into a long-running service:
 *
 *   1. reads index.config.js (if present) and server_config.json;
 *   2. loads index.js (CommonJS or ESM);
 *   3. calls its exported start(config) when available, otherwise honours the
 *      CatVod catServerFactory(handle) convention and listens on PORT.
 *
 * The process working directory is the project directory.
 */

const fs = require('fs');
const http = require('http');
const path = require('path');
const { pathToFileURL } = require('url');

const projectDir = process.cwd();

function log() {
  console.log('[run-bundle] ' + Array.prototype.slice.call(arguments).join(' '));
}

function readJson(filePath) {
  try {
    if (!fs.existsSync(filePath)) { return null; }
    return JSON.parse(fs.readFileSync(filePath, 'utf8'));
  } catch (error) {
    log('failed to read ' + filePath + ': ' + error.message);
    return null;
  }
}

async function loadModule(filePath) {
  if (!fs.existsSync(filePath)) { return null; }
  const extension = path.extname(filePath).toLowerCase();
  if (extension === '.mjs') {
    return import(pathToFileURL(filePath).href);
  }
  try {
    return require(filePath);
  } catch (error) {
    if (error && error.code === 'ERR_REQUIRE_ESM') {
      return import(pathToFileURL(filePath).href);
    }
    throw error;
  }
}

function buildConfig() {
  let config = {};
  const configPath = path.join(projectDir, 'index.config.js');
  const configCjsPath = path.join(projectDir, 'index.config.cjs');
  const legacyConfig = readJson(path.join(projectDir, 'index.config.json'));
  if (legacyConfig) { config = Object.assign(config, legacyConfig); }
  const cjsSource = fs.existsSync(configCjsPath) ? configCjsPath : (fs.existsSync(configPath) ? configPath : null);
  if (cjsSource) {
    try {
      const loaded = require(cjsSource);
      const value = loaded && loaded.__esModule && loaded.default ? loaded.default : loaded;
      if (value && typeof value === 'object') { config = Object.assign(config, value); }
    } catch (error) {
      log('failed to load config: ' + error.message);
    }
  }
  const serverConfig = readJson(path.join(projectDir, 'server_config.json'));
  if (serverConfig) { config.server = serverConfig; }
  return config;
}

async function resolveEntryModule() {
  const candidates = ['index.js', 'index.cjs', 'index.mjs', 'main.js', 'server.js'];
  for (let i = 0; i < candidates.length; i += 1) {
    const filePath = path.join(projectDir, candidates[i]);
    if (fs.existsSync(filePath)) { return { filePath: filePath, module: await loadModule(filePath) }; }
  }
  const packageJson = readJson(path.join(projectDir, 'package.json'));
  if (packageJson && packageJson.main) {
    const filePath = path.resolve(projectDir, packageJson.main);
    if (fs.existsSync(filePath)) { return { filePath: filePath, module: await loadModule(filePath) }; }
  }
  return null;
}

async function main() {
  const config = buildConfig();
  globalThis.__picktvConfig = config;
  global.config = config;
  globalThis.config = config;

  const entry = await resolveEntryModule();
  if (!entry) {
    throw new Error('No index.js / package.json main entry found in ' + projectDir);
  }
  log('loading ' + entry.filePath);
  const module = entry.module || {};

  if (typeof module.start === 'function') {
    await module.start(config);
    log('start(config) finished');
    return;
  }

  const factory = (typeof module.catServerFactory === 'function' && module.catServerFactory)
    || (typeof globalThis.catServerFactory === 'function' && globalThis.catServerFactory);
  if (factory) {
    const server = factory(function (req, res) {
      res.writeHead(404, { 'Content-Type': 'text/plain; charset=utf-8' });
      res.end('Not found');
    });
    const port = Number(process.env.PORT) > 0 ? Number(process.env.PORT) : 0;
    const host = process.env.HOST || '127.0.0.1';
    await new Promise(function (resolve, reject) {
      server.once('error', reject);
      server.listen(port, host, resolve);
    });
    log('catServerFactory listening on ' + host + ':' + server.address().port);
    return;
  }

  if (typeof module.default === 'function') {
    await module.default(config);
    return;
  }

  log('entry did not export start()/catServerFactory; assuming it starts itself');
}

main().catch(function (error) {
  const message = error && error.stack ? error.stack : String(error);
  console.error('[run-bundle] project failed to start: ' + message);
  try {
    fs.writeFileSync(path.join(process.cwd(), 'startup_error.log'), message + '\n', 'utf8');
  } catch (writeError) {
    /* ignore */
  }
  process.exit(1);
});
