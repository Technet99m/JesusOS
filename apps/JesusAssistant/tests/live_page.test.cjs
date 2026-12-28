// Run with node --test apps/JesusAssistant/tests/live_page.test.cjs
const assert = require('node:assert/strict');
const {readFileSync} = require('node:fs');
const {runInNewContext} = require('node:vm');
const test = require('node:test');

test('a lagging linked timeline cannot cover the next answer or keep its old scroll hold', async () => {
    const listeners = new Set();
    const list = {
        isConnected: true, scrollTop: 0, scrollHeight: 400, clientHeight: 100,
        getBoundingClientRect: () => ({top: 0}),
        addEventListener: (_, fn) => listeners.add(fn),
        removeEventListener: (_, fn) => listeners.delete(fn),
    };
    const row = {
        dataset: {messageId: 'first'},
        getClientRects: () => [1],
        getBoundingClientRect: () => ({bottom: 36}),
        closest: () => list,
    };
    const window = {};
    class WebSocket {
        static OPEN = 1;
        readyState = 1;
        url = 'wss://phone/';
        send() {}
    }
    const document = {
        createElement: () => ({isConnected: true}),
        documentElement: {append() {}},
        addEventListener() {},
        querySelectorAll: selector =>
            ['[data-timeline-root]', '[data-timeline-row-id]', '[data-message-role=user]']
                .includes(selector) ? [row] : [],
    };
    const location = {host: 'phone', pathname: '/linked/p/e/t'};
    runInNewContext(readFileSync(require.resolve('../res/raw/live_page.js'), 'utf8'), {
        window, document, WebSocket, location, URL, performance, requestAnimationFrame: setImmediate,
    });
    new WebSocket().send('{}');
    const ready = (id, finished) => window.josReply.ready([location.pathname], 10, finished, id);
    assert.equal(ready('first', true), false);
    await new Promise(setImmediate);
    assert.equal(ready('first', true), true);
    assert.equal(listeners.size, 1);
    // The native turn count is capped, and the second question may repeat the first.
    assert.equal(ready('', false), false);
    assert.equal(listeners.size, 0);
    assert.equal(ready('second', false), false);
    assert.equal(ready('second', true), false);
    row.dataset.messageId = 'second';
    assert.equal(ready('second', false), true);
    // A delayed search from the second turn cannot take over the third.
    assert.equal(ready('third', false), false);
    await new Promise(setImmediate);
    await new Promise(setImmediate);
    assert.equal(listeners.size, 0);
    assert.equal(ready('third', true), false);
});
