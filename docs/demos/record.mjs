#!/usr/bin/env node
// Records README demo animations by typing and running the cells of *.sc scripts in a real
// JupyterLab driven by Playwright, adapted from Almond's front-page demo recorder.
//
// Frames are captured with Chrome's screencast API along with timestamps. Time spent waiting on
// the kernel with nothing changing on screen is cut down to at most --max-idle milliseconds so
// recordings don't depend on machine speed. Frames are then cropped and encoded with ffmpeg.

import { chromium } from 'playwright-core';
import { spawn, spawnSync } from 'node:child_process';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import { performance } from 'node:perf_hooks';
import { fileURLToPath } from 'node:url';
import { parseArgs } from 'node:util';

const demosDir = path.dirname(fileURLToPath(import.meta.url));

const { values: opts, positionals } = parseArgs({
  allowPositionals: true,
  options: {
    'jupyter-cmd': { type: 'string' },
    port: { type: 'string', default: '8899' },
    kernel: { type: 'string', default: 'scala-3' },
    chrome: { type: 'string' },
    ffmpeg: { type: 'string', default: 'ffmpeg' },
    out: { type: 'string', default: path.join(demosDir, '..', 'media') },
    formats: { type: 'string', default: 'webp' },
    theme: { type: 'string', default: 'light' },
    width: { type: 'string', default: '640' },
    height: { type: 'string', default: '520' },
    scale: { type: 'string', default: '2' },
    fps: { type: 'string', default: '20' },
    'char-delay': { type: 'string', default: '40' },
    'max-idle': { type: 'string', default: '400' },
    'keep-frames': { type: 'boolean', default: false },
    help: { type: 'boolean', short: 'h', default: false },
  },
});

if (opts.help || !opts['jupyter-cmd']) {
  console.error(
    'Usage: node record.mjs --jupyter-cmd <shell command starting JupyterLab> [options] [demo.sc…]\n' +
      'Options: --port --kernel --chrome --ffmpeg --out --formats (webp,mp4,webm,gif,png) --theme (light|dark)\n' +
      '         --width --height --scale --fps --char-delay --max-idle --keep-frames'
  );
  process.exit(opts.help ? 0 : 1);
}

const width = Number(opts.width);
const height = Number(opts.height);
const scale = Number(opts.scale);
const fps = Number(opts.fps);
const charDelay = Number(opts['char-delay']);
const maxIdle = Number(opts['max-idle']);
const formats = opts.formats.split(',').filter(Boolean);
const dark = opts.theme === 'dark';
const token = 'almond-scalapy-demos';
const baseUrl = `http://127.0.0.1:${opts.port}`;

const sleep = (ms) => new Promise((resolve) => setTimeout(resolve, ms));

// Demo scripts

function parseOptions(s) {
  const result = {};
  for (const part of s.trim().split(/\s+/).filter(Boolean)) {
    const idx = part.indexOf('=');
    if (idx < 0) result[part] = 'true';
    else result[part.slice(0, idx)] = part.slice(idx + 1);
  }
  return result;
}

/** Parses a demo script: optional "// %demo ..." header, then cells starting with "// %%".
 * Cell options include `setup` (run silently before recording and remove), `pause=<ms>`,
 * and `wait=<CSS selector>`. */
function parseDemo(file) {
  const cells = [];
  let options = {};
  let current = null;
  for (const line of fs.readFileSync(file, 'utf8').split('\n')) {
    const m = /^\/\/ %%(.*)$/.exec(line);
    const demo = /^\/\/ %demo(.*)$/.exec(line);
    if (m) {
      current = { lines: [], options: parseOptions(m[1]) };
      cells.push(current);
    } else if (demo && !current) options = { ...options, ...parseOptions(demo[1]) };
    else if (current) current.lines.push(line);
  }
  for (const cell of cells) {
    while (cell.lines.length && !cell.lines[cell.lines.length - 1].trim()) cell.lines.pop();
    while (cell.lines.length && !cell.lines[0].trim()) cell.lines.shift();
    cell.source = cell.lines.join('\n');
    cell.setup = cell.options.setup === 'true';
  }
  return {
    name: path.basename(file).replace(/\.[^.]*$/, ''),
    kernel: options.kernel ?? opts.kernel,
    width: Number(options.width ?? width),
    height: Number(options.height ?? height),
    warmUp: options.warmup === 'true',
    cells,
  };
}

// JupyterLab server

function findChrome() {
  if (opts.chrome) return opts.chrome;
  const cache = path.join(os.homedir(), '.cache', 'ms-playwright');
  const candidates = fs.existsSync(cache) ? fs.readdirSync(cache).sort().reverse() : [];
  for (const dir of candidates) {
    for (const rel of [
      'chrome-headless-shell-linux64/chrome-headless-shell',
      'chrome-linux64/chrome',
      'chrome-linux/chrome',
    ]) {
      const p = path.join(cache, dir, rel);
      if (fs.existsSync(p)) return p;
    }
  }
  return undefined;
}

function writeSettings(settingsDir) {
  const settings = {
    '@jupyterlab/apputils-extension/themes': {
      theme: dark ? 'JupyterLab Dark' : 'JupyterLab Light',
      'adaptive-theme': false,
      'theme-scrollbars': true,
      overrides: { 'code-font-size': '15px', 'content-font-size1': '15px' },
    },
    '@jupyterlab/apputils-extension/notification': { checkForUpdates: false, fetchNews: 'false' },
    '@jupyterlab/completer-extension/manager': { autoCompletion: false },
    '@jupyterlab/codemirror-extension/plugin': {
      defaultConfig: { autoClosingBrackets: false, indentUnit: '2' },
    },
    '@jupyterlab/notebook-extension/tracker': {
      codeCellConfig: { autoClosingBrackets: false, lineNumbers: false, lineWrap: false },
      windowingMode: 'none',
    },
  };
  for (const [id, value] of Object.entries(settings)) {
    const file = path.join(settingsDir, `${id}.jupyterlab-settings`);
    fs.mkdirSync(path.dirname(file), { recursive: true });
    fs.writeFileSync(file, JSON.stringify(value, null, 2));
  }
}

const disabledExtensions = ['@lckr/jupyterlab_variableinspector', '@jupyter-ai/core'];

async function startJupyter(workDir) {
  const rootDir = path.join(workDir, 'notebooks');
  const settingsDir = path.join(workDir, 'settings');
  const configDir = path.join(workDir, 'config');
  fs.mkdirSync(rootDir, { recursive: true });
  writeSettings(settingsDir);
  fs.mkdirSync(path.join(configDir, 'labconfig'), { recursive: true });
  fs.writeFileSync(
    path.join(configDir, 'labconfig', 'page_config.json'),
    JSON.stringify({ disabledExtensions: Object.fromEntries(disabledExtensions.map((e) => [e, true])) })
  );
  const args = [
    '--no-browser',
    `--port=${opts.port}`,
    '--ip=127.0.0.1',
    `--IdentityProvider.token=${token}`,
    `--ServerApp.root_dir=${rootDir}`,
    '--LabApp.expose_app_in_browser=True',
    '--FileContentsManager.delete_to_trash=False',
  ];
  const logFile = path.join(workDir, 'jupyter.log');
  const log = fs.openSync(logFile, 'w');
  const proc = spawn('sh', ['-c', `${opts['jupyter-cmd']} "$@"`, 'sh', ...args], {
    env: {
      ...process.env,
      JUPYTER_CONFIG_DIR: configDir,
      JUPYTERLAB_SETTINGS_DIR: settingsDir,
      JUPYTERLAB_WORKSPACES_DIR: path.join(workDir, 'workspaces'),
    },
    stdio: ['ignore', log, log],
    detached: true,
  });
  const deadline = Date.now() + 180_000;
  for (;;) {
    if (proc.exitCode !== null) throw new Error(`JupyterLab exited, see ${logFile}`);
    try {
      const resp = await fetch(`${baseUrl}/api/status?token=${token}`);
      if (resp.ok) break;
    } catch {}
    if (Date.now() > deadline) throw new Error(`JupyterLab didn't start, see ${logFile}`);
    await sleep(500);
  }
  return {
    stop: async () => {
      const exited = new Promise((resolve) => proc.once('exit', resolve));
      const kill = (signal) => {
        try {
          process.kill(-proc.pid, signal);
        } catch {}
      };
      if (proc.exitCode === null && proc.signalCode === null) {
        kill('SIGTERM');
        if ((await Promise.race([exited, sleep(10_000).then(() => 'timeout')])) === 'timeout') {
          kill('SIGKILL');
          await exited;
        }
      }
      kill('SIGKILL');
    },
  };
}

async function api(method, p, body) {
  const resp = await fetch(`${baseUrl}/api/${p}?token=${token}`, {
    method,
    headers: { 'Content-Type': 'application/json' },
    body: body && JSON.stringify(body),
  });
  if (!resp.ok) throw new Error(`${method} /api/${p}: ${resp.status} ${await resp.text()}`);
  return resp.status === 204 ? null : resp.json();
}

// Recording

class Recorder {
  constructor(cdp) {
    this.cdp = cdp;
    this.frames = [];
    this.idleSpans = [];
    this.lastFrameTime = 0;
    cdp.on('Page.screencastFrame', ({ data, sessionId }) => {
      cdp.send('Page.screencastFrameAck', { sessionId }).catch(() => {});
      if (this.frames.length && this.frames[this.frames.length - 1].data === data) return;
      const t = performance.now();
      this.frames.push({ t, data });
      this.lastFrameTime = t;
    });
  }
  async start() {
    await this.cdp.send('Page.startScreencast', {
      format: 'png',
      maxWidth: 8192,
      maxHeight: 8192,
      everyNthFrame: 1,
    });
    await this.waitForQuiet(300, 5000);
    this.t0 = performance.now();
  }
  async stop() {
    this.t1 = performance.now();
    await this.cdp.send('Page.stopScreencast');
  }
  async waitForQuiet(quiet, timeout) {
    const deadline = performance.now() + timeout;
    while (performance.now() - this.lastFrameTime < quiet && performance.now() < deadline)
      await sleep(50);
  }
  async idle(f) {
    const start = performance.now();
    try {
      return await f();
    } finally {
      this.idleSpans.push([start, performance.now()]);
    }
  }
  timeline() {
    const times = this.frames.map((f) => f.t);
    const cuts = [];
    for (const [a, b] of this.idleSpans) {
      const points = [a, ...times.filter((t) => t > a && t < b), b];
      for (let i = 1; i < points.length; i++)
        if (points[i] - points[i - 1] > maxIdle) cuts.push([points[i - 1] + maxIdle, points[i]]);
    }
    return (t) => {
      let cut = 0;
      for (const [a, b] of cuts)
        if (t >= b) cut += b - a;
        else if (t > a) cut += t - a;
      return t - this.t0 - cut;
    };
  }
  writeFrames(dir) {
    fs.mkdirSync(dir, { recursive: true });
    const warp = this.timeline();
    const startIdx = Math.max(0, this.frames.findLastIndex((f) => f.t <= this.t0));
    const frames = this.frames
      .slice(startIdx)
      .filter((f) => f.t <= this.t1)
      .map((f, i) => ({ ...f, vt: i === 0 ? 0 : warp(f.t) }));
    const end = warp(this.t1);
    const lines = ['ffconcat version 1.0'];
    frames.forEach((f, i) => {
      const file = `frame-${String(i).padStart(5, '0')}.png`;
      fs.writeFileSync(path.join(dir, file), Buffer.from(f.data, 'base64'));
      const next = i + 1 < frames.length ? frames[i + 1].vt : end;
      lines.push(`file '${file}'`, `duration ${(Math.max(next - f.vt, 0) / 1000).toFixed(4)}`);
    });
    lines.push(`file 'frame-${String(frames.length - 1).padStart(5, '0')}.png'`);
    fs.writeFileSync(path.join(dir, 'frames.ffconcat'), lines.join('\n') + '\n');
    return { count: frames.length, duration: end / 1000 };
  }
}

function encode(framesDir, duration, crop, outBase) {
  const input = [
    '-y', '-loglevel', 'error',
    '-f', 'concat', '-safe', '0', '-i', path.join(framesDir, 'frames.ffconcat'),
    '-t', duration.toFixed(3),
  ];
  const cropF = `crop=${crop.w}:${crop.h}:${crop.x}:${crop.y}`;
  const outputs = {
    webp: [
      '-vf', `${cropF},fps=${fps}`,
      '-c:v', 'libwebp_anim', '-lossless', '0', '-compression_level', '6', '-q:v', '78',
      '-loop', '0', '-an',
    ],
    mp4: [
      '-vf', `${cropF},fps=${fps},format=yuv420p`,
      '-c:v', 'libx264', '-preset', 'veryslow', '-crf', '26', '-tune', 'animation',
      '-movflags', '+faststart', '-an',
    ],
    webm: [
      '-vf', `${cropF},fps=${fps},format=yuv420p`,
      '-c:v', 'libvpx-vp9', '-crf', '38', '-b:v', '0', '-row-mt', '1', '-an',
    ],
    gif: [
      '-vf',
      `${cropF},fps=15,scale=iw/2:-1:flags=lanczos,split[a][b];` +
        '[a]palettegen=stats_mode=diff[p];[b][p]paletteuse=dither=bayer:bayer_scale=5:diff_mode=rectangle',
    ],
  };
  for (const format of formats) {
    const out = `${outBase}.${format}`;
    if (format === 'png') {
      const last = fs.readdirSync(framesDir).filter((f) => f.endsWith('.png')).sort().pop();
      run(opts.ffmpeg, ['-y', '-loglevel', 'error', '-i', path.join(framesDir, last), '-vf', cropF, out]);
    } else if (outputs[format]) run(opts.ffmpeg, [...input, ...outputs[format], out]);
    else throw new Error(`Unsupported format: ${format}`);
    console.error(`  wrote ${path.relative(process.cwd(), out)} (${(fs.statSync(out).size / 1024).toFixed(0)} KiB)`);
  }
}

function run(cmd, args) {
  const res = spawnSync(cmd, args, { stdio: 'inherit' });
  if (res.status !== 0) throw new Error(`${cmd} ${args.join(' ')} failed (${res.status ?? res.error})`);
}

// Driving JupyterLab

async function waitForCellDone(page, idx, demoName) {
  await page.waitForFunction(
    (idx) => {
      const cell = window.jupyterapp.shell.currentWidget.content.widgets[idx];
      return cell && cell.model.executionCount !== null && cell.model.executionState !== 'running';
    },
    idx,
    { timeout: 600_000, polling: 50 }
  );
  const reply = await page.evaluate(() => window.demoExecuteReplies.at(-1));
  if (reply?.status !== 'ok')
    throw new Error(
      `Cell ${idx} of ${demoName} failed: ${reply?.ename ?? ''} ${reply?.evalue ?? reply?.status}`
    );
}

async function typeCell(page, source) {
  const lines = source.split('\n');
  for (const [i, line] of lines.entries()) {
    const indent = /^\s*/.exec(line)[0];
    if (i > 0) {
      await page.evaluate((text) => {
        const view = window.jupyterapp.shell.currentWidget.content.activeCell.editor.editor;
        view.dispatch(view.state.replaceSelection(text));
      }, '\n' + indent);
      await sleep(charDelay * 3);
    }
    for (const ch of line.slice(indent.length)) {
      await page.keyboard.type(ch);
      await sleep(charDelay * (0.6 + 0.8 * Math.random()));
    }
  }
}

async function recordDemo(browser, demo, workDir, { warmUp = false } = {}) {
  const nbPath = `${demo.name}.ipynb`;
  const spec = (await api('GET', 'kernelspecs')).kernelspecs[demo.kernel]?.spec;
  if (!spec) throw new Error(`Kernel ${demo.kernel} of ${demo.name} not found`);
  const kernelspec = { name: demo.kernel, display_name: spec.display_name, language: spec.language };
  await api('PUT', `contents/${nbPath}`, {
    type: 'notebook',
    format: 'json',
    content: {
      cells: [{ id: 'cell-0', cell_type: 'code', source: '', metadata: {}, outputs: [], execution_count: null }],
      metadata: { kernelspec },
      nbformat: 4,
      nbformat_minor: 5,
    },
  });

  const context = await browser.newContext({
    viewport: { width: demo.width, height: demo.height },
    deviceScaleFactor: scale,
    colorScheme: dark ? 'dark' : 'light',
  });
  const page = await context.newPage();
  try {
    await page.goto(`${baseUrl}/lab/tree/${nbPath}?token=${token}&reset`);
    await page.waitForFunction(
      () => {
        const w = window.jupyterapp?.shell?.currentWidget;
        const kernel = w?.sessionContext?.session?.kernel;
        return w?.content?.widgets?.length > 0 && w.sessionContext.isReady && kernel?.status === 'idle';
      },
      null,
      { timeout: 300_000, polling: 250 }
    );

    await page.evaluate(async () => {
      const app = window.jupyterapp;
      app.shell.mode = 'single-document';
      app.shell.collapseLeft();
      app.shell.collapseRight();
      if (app.shell.isTopInSimpleModeVisible()) app.shell.toggleTopInSimpleModeVisibility();
      for (const side of ['left', 'right'])
        if (app.shell.isSideTabBarVisible(side)) app.shell.toggleSideTabBarVisibility(side);
      if (app.commands.isToggled('statusbar:toggle')) await app.commands.execute('statusbar:toggle');
      const w = app.shell.currentWidget;
      window.demoExecuteReplies = [];
      const listen = (kernel) =>
        kernel?.anyMessage.connect((_, { msg, direction }) => {
          if (direction === 'recv' && msg.header.msg_type === 'execute_reply')
            window.demoExecuteReplies.push(msg.content);
        });
      listen(w.sessionContext.session.kernel);
      w.sessionContext.kernelChanged.connect((_, change) => listen(change.newValue));
      w.toolbar.setHidden(true);
      w.content.activeCellIndex = 0;
      w.content.mode = 'edit';
      w.content.activeCell.editor.focus();
    });
    await page.addStyleTag({
      content: `
        .cm-cursorLayer { animation: none !important; }
        .jp-cell-toolbar, .jp-Notebook-footer, .lm-DockPanel-tabBar, .jp-toast-container,
        .jp-Notebook-cellPlaceholder { display: none !important; }
      `,
    });
    await sleep(400);

    // Run setup cells silently before recording starts, then remove them so the recorded notebook
    // starts cleanly with the visible demo cells.
    const setupCells = demo.cells.filter((c) => c.setup);
    const visibleCells = demo.cells.filter((c) => !c.setup);
    if (setupCells.length > 0) {
      for (const [i, cell] of setupCells.entries()) {
        await page.evaluate(
          ([idx, source]) => {
            const nb = window.jupyterapp.shell.currentWidget.content;
            nb.activeCellIndex = idx;
            nb.widgets[idx].model.sharedModel.setSource(source);
          },
          [i, cell.source]
        );
        await page.keyboard.press('Shift+Enter');
        await waitForCellDone(page, i, demo.name);
      }
      await page.evaluate((count) => {
        const nb = window.jupyterapp.shell.currentWidget.content;
        const shared = nb.model.sharedModel;
        for (let i = count - 1; i >= 0; i--) shared.deleteCell(i);
        nb.activeCellIndex = 0;
        nb.mode = 'edit';
        nb.activeCell.editor.focus();
      }, setupCells.length);
      await sleep(300);
    }

    const box = await page.evaluate(() => {
      const node = window.jupyterapp.shell.currentWidget.content.node;
      const r = node.getBoundingClientRect();
      return { x: r.x, y: r.y, w: r.width, h: r.height };
    });
    const even = (v) => 2 * Math.floor((v * scale) / 2);
    const crop = { x: even(box.x), y: even(box.y), w: even(box.w), h: even(box.h) };

    const cdp = await context.newCDPSession(page);
    const rec = new Recorder(cdp);
    await rec.start();
    await sleep(600);

    for (const [idx, cell] of visibleCells.entries()) {
      await typeCell(page, cell.source);
      const actual = await page.evaluate(
        (idx) => window.jupyterapp.shell.currentWidget.content.widgets[idx].model.sharedModel.getSource(),
        idx
      );
      if (actual !== cell.source)
        throw new Error(`Cell ${idx} of ${demo.name}: typed ${JSON.stringify(cell.source)} but got ${JSON.stringify(actual)}`);
      const overflow = await page.evaluate((idx) => {
        const scroller = window.jupyterapp.shell.currentWidget.content.widgets[idx].node.querySelector('.cm-scroller');
        return scroller.scrollWidth - scroller.clientWidth;
      }, idx);
      if (overflow > 1)
        throw new Error(
          `Cell ${idx} of ${demo.name} is ${overflow} pixels too wide for the viewport, shorten its lines`
        );
      await sleep(250);
      await page.keyboard.press('Shift+Enter');
      await rec.idle(async () => {
        await waitForCellDone(page, idx, demo.name);
        if (cell.options.wait)
          await page.waitForFunction(
            ([idx, sel]) =>
              window.jupyterapp.shell.currentWidget.content.widgets[idx].node.querySelector(sel),
            [idx, cell.options.wait],
            { timeout: 120_000, polling: 50 }
          );
        await rec.waitForQuiet(250, 10_000);
      });
      await sleep(Number(cell.options.pause ?? 1200));
    }
    await sleep(2500);
    await rec.stop();
    if (warmUp) return;

    const framesDir = path.join(workDir, `frames-${demo.name}${dark ? '-dark' : ''}`);
    const { count, duration } = rec.writeFrames(framesDir);
    console.error(`  ${count} frames, ${duration.toFixed(1)} s`);
    fs.mkdirSync(opts.out, { recursive: true });
    encode(framesDir, duration, crop, path.join(opts.out, `${demo.name}${dark ? '-dark' : ''}`));
    if (!opts['keep-frames']) fs.rmSync(framesDir, { recursive: true, force: true });
    else console.error(`  frames kept in ${framesDir}`);
  } catch (e) {
    const screenshot = path.join(workDir, `${demo.name}-failure.png`);
    await page.screenshot({ path: screenshot }).catch(() => {});
    console.error(`  failed, screenshot of the page in ${screenshot}`);
    throw e;
  } finally {
    await context.close();
    for (const session of await api('GET', 'sessions').catch(() => []))
      if (session.path === nbPath) await api('DELETE', `sessions/${session.id}`).catch(() => {});
    await api('DELETE', `contents/${nbPath}`).catch(() => {});
  }
}

// Main

const demoFiles = positionals.length
  ? positionals
  : fs.readdirSync(demosDir).filter((f) => f.endsWith('.sc')).sort().map((f) => path.join(demosDir, f));

const workDir = fs.mkdtempSync(path.join(os.tmpdir(), 'almond-scalapy-demos-'));
console.error(`Starting JupyterLab (logs in ${workDir}/jupyter.log)`);
const server = await startJupyter(workDir);
const browser = await chromium.launch({
  executablePath: findChrome(),
  args: [`--force-device-scale-factor=${scale}`],
});
let failed = false;
try {
  const demos = demoFiles.map(parseDemo);
  for (const demo of demos) {
    if (demo.warmUp) {
      console.error(`Warming up ${demo.name}`);
      await recordDemo(browser, demo, workDir, { warmUp: true });
    }
    console.error(`Recording ${demo.name}`);
    await recordDemo(browser, demo, workDir);
  }
} catch (e) {
  failed = true;
  console.error(e);
} finally {
  await browser.close();
  await server.stop();
  if (!failed && !opts['keep-frames']) fs.rmSync(workDir, { recursive: true, force: true });
}
process.exit(failed ? 1 : 0);
