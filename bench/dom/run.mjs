#!/usr/bin/env node
// hammer DOM benchmark runner. See bench/dom/README.md.
//
//   node bench/dom/run.mjs [--ref GITREF] [--scenario REGEX] [--iterations N]
//                          [--layout] [--no-build]
//
// Release-builds the working tree, and hammer's src at --ref with the same
// benchmark app, then alternates between them. Table on stdout, progress on
// stderr. Exit 1 on a build or page error.

import puppeteer from 'puppeteer-core';
import http from 'node:http';
import fs from 'node:fs';
import path from 'node:path';
import { execFileSync } from 'node:child_process';
import { fileURLToPath } from 'node:url';

const ROOT = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '../..');
const BENCH = path.join(ROOT, 'target/bench');
const CHROME = process.env.CHROME || '/snap/bin/chromium';
const ROUNDS = 4; // fresh pages per variant, start order rotating
const WARMUPS = 15;

function parseArgs(argv) {
  const o = { ref: null, scenario: '', iterations: 25, layout: false, build: true };
  for (let i = 0; i < argv.length; i++) {
    const a = argv[i], v = () => {
      if (i + 1 >= argv.length) throw new Error(`missing value for ${a}`);
      return argv[++i];
    };
    switch (a) {
      case '--ref': o.ref = v(); break;
      case '--scenario': o.scenario = v(); break;
      case '--iterations': o.iterations = parseInt(v(), 10); break;
      case '--layout': o.layout = true; break;
      case '--no-build': o.build = false; break;
      case '-h': case '--help':
        console.log('usage: node bench/dom/run.mjs [--ref GITREF] [--scenario REGEX] [--iterations N] [--layout] [--no-build]');
        process.exit(0);
        break;
      default: throw new Error(`unknown argument ${a}`);
    }
  }
  if (!(o.iterations > 0)) throw new Error('--iterations must be a positive number');
  return o;
}

// ---- builds

const release = cwd => execFileSync('npx', ['shadow-cljs', 'release', 'bench-dom-ops'],
  { cwd, stdio: ['ignore', 2, 2] });

function buildRef(ref, build) {
  const git = (...a) => execFileSync('git', a, { cwd: ROOT, maxBuffer: 1 << 28 });
  const sha = git('rev-parse', '--verify', `${ref}^{commit}`).toString().trim();
  const dir = path.join(BENCH, 'dom-ref', sha);
  if (build) {
    fs.rmSync(path.join(dir, 'src'), { recursive: true, force: true });
    fs.mkdirSync(dir, { recursive: true });
    execFileSync('tar', ['-x', '-C', dir], { input: git('archive', sha, 'src') });
    fs.copyFileSync(path.join(ROOT, 'package.json'), path.join(dir, 'package.json'));
    if (!fs.existsSync(path.join(dir, 'node_modules')))
      fs.symlinkSync(path.join(ROOT, 'node_modules'), path.join(dir, 'node_modules'));
    fs.writeFileSync(path.join(dir, 'shadow-cljs.edn'),
      `{:source-paths ["src" "${path.relative(dir, path.join(ROOT, 'bench/dom/src'))}"]
 :builds {:bench-dom-ops {:target :browser :output-dir "out" :asset-path "."
                          :modules {:main {:init-fn bench-dom.main/main}}}}}\n`);
    release(dir);
  }
  return { sha, js: path.join(dir, 'out/main.js') };
}

// ---- browser

function serve(variants) {
  const srv = http.createServer((req, res) => {
    // cross-origin isolated: performance.now() at 5 µs instead of 100 µs
    res.setHeader('Cross-Origin-Opener-Policy', 'same-origin');
    res.setHeader('Cross-Origin-Embedder-Policy', 'require-corp');
    res.setHeader('cache-control', 'no-store');
    const [, i, file] = req.url.split('/');
    const v = variants[i];
    if (v && file === 'main.js') {
      res.setHeader('content-type', 'text/javascript; charset=utf-8');
      res.end(fs.readFileSync(v.js));
    } else if (v && !file) {
      res.setHeader('content-type', 'text/html; charset=utf-8');
      res.end('<!doctype html><link rel="icon" href="data:,"><body><div id="main"></div><script src="main.js"></script>');
    } else { res.writeHead(404); res.end(); }
  });
  return new Promise(r => srv.listen(0, '127.0.0.1', () => r(srv)));
}

// runs in the page
function measure(name, n, layout) {
  const ts = [];
  for (let i = 0; i < n; i++) {
    window.reset(name);
    document.body.offsetHeight;
    window.gc();
    const t = performance.now();
    window.go(name);
    if (layout) document.body.offsetHeight;
    ts.push(performance.now() - t);
  }
  return ts;
}

// 30th percentile: less sensitive to GC and scheduling than the median
const p30 = xs => [...xs].sort((a, b) => a - b)[Math.floor(xs.length * 0.3)];

async function main() {
  const o = parseArgs(process.argv.slice(2));
  const tree = { label: 'working tree', js: path.join(BENCH, 'bench-dom-ops/main.js') };
  let variants = [tree];
  if (o.ref) {
    const { sha, js } = buildRef(o.ref, o.build);
    // the ref twice: its second column shows the noise
    variants = [{ label: `${o.ref} (${sha.slice(0, 7)})`, js }, { label: 'same again', js }, tree];
  }
  if (o.build) release(ROOT);
  for (const v of variants)
    if (!fs.existsSync(v.js)) throw new Error(`missing ${v.js}: run without --no-build`);

  const srv = await serve(variants);
  const browser = await puppeteer.launch({ executablePath: CHROME, headless: true,
    args: ['--js-flags=--expose-gc', '--no-first-run', '--disable-extensions'], protocolTimeout: 600000 });
  const errors = [];
  const open = async i => {
    const p = await browser.newPage();
    p.on('pageerror', e => errors.push(`${variants[i].label}: ${e.message}`));
    p.on('console', m => { if (m.type() === 'error') errors.push(`${variants[i].label}: ${m.text()}`); });
    await p.goto(`http://127.0.0.1:${srv.address().port}/${i}/`);
    return p;
  };
  try {
    const p0 = await open(0);
    const re = new RegExp(o.scenario);
    const names = ((await p0.evaluate(() => window.names)) || []).filter(n => re.test(n));
    await p0.close();
    if (!names.length) throw new Error(errors[0] || `no scenario matches ${o.scenario}`);

    console.log(`${o.layout ? 'script + layout' : 'script'} time, ms${o.ref ? ' (ratio to the first column)' : ''}\n`);
    console.log(`| | ${variants.map(v => v.label).join(' | ')} |`);
    console.log(`|---|${variants.map(() => '---').join('|')}|`);
    const logs = variants.map(() => 0);
    for (const name of names) {
      const big = name === 'create10k';
      const samples = variants.map(() => []);
      for (let r = 0; r < ROUNDS; r++) for (let j = 0; j < variants.length; j++) {
        const i = (j + r) % variants.length;
        const p = await open(i);
        await p.evaluate(n => window.prep(n), name);
        await p.evaluate(measure, name, big ? 2 : WARMUPS, o.layout);
        samples[i].push(...await p.evaluate(measure, name, big ? 4 : o.iterations, o.layout));
        await p.close();
      }
      if (errors.length) throw new Error(`${name}: ${errors.join('; ')}`);
      const ms = samples.map(p30);
      ms.forEach((v, i) => { logs[i] += Math.log(v / ms[0]); });
      console.log(`| ${name} | ${ms.map((v, i) => v.toFixed(3) + (i ? ` (${(v / ms[0]).toFixed(2)})` : '')).join(' | ')} |`);
    }
    if (o.ref) console.log(`| geometric mean | ${logs.map((l, i) => i ? Math.exp(l / names.length).toFixed(2) : '').join(' | ')} |`);
  } finally {
    await browser.close();
    srv.close();
  }
}

main().catch(e => { console.error('bench/dom:', e.message); process.exit(1); });
