'use strict';
const { test } = require('node:test');
const assert = require('node:assert/strict');
const { suggestions } = require('./parser.js');
const vm = require('node:vm');
const fs = require('node:fs');
const path = require('node:path');

test('literal entries and defaults', () => {
  assert.deepEqual(suggestions('# synthetic\nHost alpha\n HostName server.example\n Port 2222\n User demo\nHost beta\n'), [
    { alias: 'alpha', hostname: 'server.example', port: '2222', user: 'demo' },
    { alias: 'beta', hostname: 'beta', port: '22', user: '' },
  ]);
});
test('advanced or ambiguous configuration never supplies misleading suggestions', () => {
  for (const input of [
    'Include other\nHost a\n User u', 'Host *\n User x\nHost a', 'Match all\nHost a',
    'Host before\n User u\nMatch exec arbitrary\nHost after\n User v',
    'Host before\nInclude secret\nHost after\n User v',
    'Host a b\n User x', 'Host a\n ProxyJump other', 'Host a\n HostName %h',
    'Host a\n User "user"', 'Host a\n Port 0', 'Host a\n Port 65536',
    'Host a\n User first\n User second', 'Host a\nHost A', 'User root\nHost a',
    'Host a\n HostName host\0name', 'x'.repeat(65537),
  ]) assert.deepEqual(suggestions(input), [], input.slice(0, 100));
  assert.deepEqual(suggestions('Host bad\n ProxyCommand nope\nHost good\n User demo'), [
    { alias: 'good', hostname: 'good', port: '22', user: 'demo' },
  ]);
});

test('selection fills only editable details and clear prevents stale reads', async () => {
  class Element {
    constructor() { this.value = ''; this.files = []; this.children = []; this.handlers = {}; this.textContent = ''; }
    addEventListener(name, fn) { this.handlers[name] = fn; }
    replaceChildren() { this.children = []; }
    append(child) { this.children.push(child); }
    focus() { this.focused = true; }
  }
  const elements = Object.fromEntries(['config', 'status', 'results', 'clear', 'reset', 'hostname', 'port', 'user'].map(id => [id, new Element()]));
  const document = { querySelector: s => elements[s.slice(1)], getElementById: id => elements[id], createElement: () => new Element() };
  vm.runInNewContext(fs.readFileSync(path.join(__dirname, 'app.js'), 'utf8'), { document, suggestions });
  elements.hostname.value = 'manual.test';
  elements.port.value = '2022';
  elements.user.value = 'manual';
  elements.config.files = [{ size: 90, text: async () => 'Host alpha\n HostName first.test\n User alice\nHost beta\n HostName second.test\n Port 2222\n User bob' }];
  await elements.config.handlers.change();
  assert.deepEqual(elements.results.children.map(button => button.textContent), ['alpha', 'beta']);
  assert.deepEqual([elements.hostname.value, elements.port.value, elements.user.value], ['manual.test', '2022', 'manual']);
  elements.results.children[1].handlers.click();
  assert.deepEqual([elements.hostname.value, elements.port.value, elements.user.value], ['second.test', '2222', 'bob']);
  elements.hostname.value = 'edited.test';
  assert.equal(elements.hostname.value, 'edited.test');
  assert.match(elements.status.textContent, /no connection/i);
  elements.reset.handlers.click();
  assert.equal(elements.hostname.value, '');
  assert.equal(elements.port.value, '22');
  elements.config.files = [{ size: 9, text: async () => 'Host demo' }];
  await elements.config.handlers.change();
  elements.results.children[0].handlers.click();
  assert.equal(elements.user.value, '');
  assert.match(elements.status.textContent, /enter one/i);
  let resolve;
  elements.config.files = [{ size: 10, text: () => new Promise(r => { resolve = r; }) }];
  const pending = elements.config.handlers.change();
  elements.clear.handlers.click();
  resolve('Host stale');
  await pending;
  assert.equal(elements.results.children.length, 0);
  assert.match(elements.status.textContent, /No file selected/);
});
