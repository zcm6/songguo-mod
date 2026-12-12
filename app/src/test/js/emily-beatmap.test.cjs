'use strict';
// Run with node --test app/src/test/js/emily-beatmap.test.cjs.
// node:test treats leaked promise rejections as failures, just like Emily's global handler.
const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const vm = require('node:vm');
const script = fs.readFileSync(path.join(__dirname, '../../main/assets/emily/beatmap.js'), 'utf8');

function scene(decode) {
    const observed = { closed: 0, decoded: 0, rendered: 0 };
    const ctx = {
        document: { hidden: false },
        requestIdleCallback: fn => fn(),
        audio: { paused: true, duration: 12 },
        currentBeatMap: null, beatCam: { events: [] },
        scheduledBeatPulse: 0, scheduledBeatFlag: false,
        fetch: async () => ({ ok: true, arrayBuffer: async () => new ArrayBuffer(16) }),
        AudioContext: class {
            sampleRate = 44100;
            decodeAudioData(bytes, ok, fail) { observed.decoded++; return decode(ok, fail); }
            close() { observed.closed++; return Promise.resolve(); }
        },
        OfflineAudioContext: class {
            constructor() {
                // Decoding succeeded and reached the first real filter pass. No synthetic map.
                observed.rendered++;
                throw new Error('Stop at filter boundary');
            }
        }
    };
    ctx.window = ctx;
    vm.runInNewContext(script, ctx, { filename: 'beatmap.js' });
    return { ...ctx.EmilyBeatMap, observed };
}

const failure = () => new DOMException('Unsupported audio', 'EncodingError');
const flush = () => new Promise(resolve => setImmediate(resolve));
for (const [name, decode] of [
    ['callback and rejected Promise', (_, fail) => { const error = failure(); fail(error); return Promise.reject(error); }],
    ['legacy callback only', (_, fail) => fail(failure())],
    ['Promise only', () => Promise.reject(failure())],
    ['synchronous decode failure', () => { throw failure(); }]
]) {
    test(name + ' leaves optional beat analysis unavailable and the host alive', { timeout: 1500 }, async () => {
        const host = scene(decode);
        for (const generation of [1, 2]) {
            assert.equal(await host.load('/emily/media/' + generation, generation, { mediaKey: 'fixture' }), null);
            await flush();
            assert.equal(host.state().phase, 'unavailable');
            assert.equal(host.state().busy, false);
            assert.equal(host.state().cache.entries, 0);
            assert.equal(host.observed.closed, generation);
            assert.equal(host.observed.decoded, generation);
            assert.equal(host.observed.rendered, 0);
            host.step(1 / 60);
        }
    });
}

test('a late decode error cannot invalidate a reset scene', async () => {
    let complete;
    const host = scene((ok, fail) => new Promise((resolve, reject) => {
        complete = () => { const error = failure(); fail(error); reject(error); };
    }));
    const pending = host.load('/emily/media/1', 1, { mediaKey: 'fixture' });
    await flush();
    host.reset();
    complete();
    await pending;
    await flush();
    assert.equal(host.state().phase, 'idle');
    assert.equal(host.observed.closed, 1);
});

test('a failed previous track does not clear the next analysis status', async () => {
    const complete = [];
    const host = scene((ok, fail) => new Promise((resolve, reject) => {
        complete.push(() => { const error = failure(); fail(error); reject(error); });
    }));
    const first = host.load('/emily/media/1', 1, { mediaKey: 'fixture-a' });
    await flush();
    const next = host.load('/emily/media/2', 2, { mediaKey: 'fixture-b' });
    await flush();
    const message = host.state().message;
    assert.ok(message);
    complete[0]();
    await first;
    await flush();
    assert.equal(host.state().generation, 2);
    assert.equal(host.state().phase, 'analyzing');
    assert.equal(host.state().message, message);
    assert.equal(host.state().busy, true);
    complete[1]();
    await next;
    await flush();
    assert.equal(host.observed.closed, 2);
});

test('successful callback and Promise cause a single filter pass', async () => {
    const host = scene(ok => {
        const buffer = { length: 44100, sampleRate: 44100, duration: 1 };
        ok(buffer);
        return Promise.resolve(buffer);
    });
    await host.load('/emily/media/1', 1, { mediaKey: 'fixture' });
    await flush();
    assert.deepEqual(host.observed, { closed: 1, decoded: 1, rendered: 1 });
});
