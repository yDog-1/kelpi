const { test } = require('node:test');
const assert = require('node:assert/strict');
const { readFileSync } = require('node:fs');
const vm = require('node:vm');
const path = require('node:path');

function openPreview() {
  const handlers = {};
  const root = {
    set innerHTML(html) {
      this.html = html;
      this.fields = [...html.matchAll(/data-draft="([^"]+)"/g)].map(match => ({ dataset: { draft: match[1] }, value: '' }));
    },
    get innerHTML() { return this.html; },
    addEventListener(type, handler) { handlers[type] = handler; },
    querySelectorAll(selector) { return selector === '[data-draft]' ? this.fields : []; },
  };
  vm.runInNewContext(readFileSync(path.join(__dirname, 'preview.js'), 'utf8'), {
    document: { getElementById: () => root },
  });
  return {
    root,
    select(id, host = 'fixture-host') { handlers.click({ target: { closest: () => ({ dataset: { host, select: id }, closest: () => null }) } }); },
    type(id, value) {
      const draft = `fixture-host/${id}`;
      const field = { dataset: { draft }, value };
      root.fields = [field, { dataset: { draft }, value: '' }, { dataset: { draft }, value: '' }];
      handlers.input({ target: field });
      return root.fields;
    },
  };
}
function agentButtons(html, id) {
  return [...html.matchAll(new RegExp(`<button[^>]*data-select="${id}"[^>]*>(.*?)</button>`, 'gs'))].map(match => match[1]);
}

test('all three layouts show each synthetic state and stale as Unknown', () => {
  const { root } = openPreview();
  for (const [id, label] of Object.entries({ atlas: 'Needs you', birch: 'Done', cedar: 'Working', dune: 'Idle', elm: 'Unknown', fjord: 'Unknown' })) {
    const buttons = agentButtons(root.innerHTML, id);
    assert.equal(buttons.length, 3, id);
    for (const button of buttons) assert.match(button, new RegExp(`>${label}</span>`));
  }
  for (const button of agentButtons(root.innerHTML, 'fjord')) {
    assert.match(button, /Stale snapshot/);
    assert.doesNotMatch(button, />Working<|>Done</);
  }
});

test('priority layout groups each fixture by its displayed status', () => {
  const { root } = openPreview();
  const priority = root.innerHTML.split('<article class="panel">')[1];
  const groups = [...priority.matchAll(/<section class="group"><h3>(.*?)<\/h3>(.*?)<\/section>/gs)];
  assert.deepEqual(groups.map(group => group[1]), ['Needs you', 'Done', 'Working', 'Idle', 'Unknown']);
  for (const [index, ids] of [['atlas'], ['birch'], ['cedar'], ['dune'], ['elm', 'fjord']].entries()) {
    assert.deepEqual([...groups[index][2].matchAll(/data-select="([^"]+)"/g)].map(match => match[1]), ids);
  }
});

test('selecting each synthetic row opens that fixture including the stale row', () => {
  const preview = openPreview();
  for (const [id, name] of Object.entries({ atlas: 'Atlas', birch: 'Birch', cedar: 'Cedar', dune: 'Dune', elm: 'Elm', fjord: 'Fjord' })) {
    preview.select(id);
    assert.equal((preview.root.innerHTML.match(new RegExp(`Draft for ${name}`, 'g')) || []).length, 3);
    for (const button of agentButtons(preview.root.innerHTML, id)) {
      assert.ok(button.includes(`<strong>${name}</strong>`));
    }
  }
  assert.equal((preview.root.innerHTML.match(/Fixture: the last information is stale\./g) || []).length, 3);
});

test('row selection restores focus to the same layout for pointer and keyboard activation', () => {
  for (const detail of [0, 1]) {
    let focused = null;
    const handlers = {};
    const panels = Array.from({ length: 3 }, (_, index) => ({
      querySelector(selector) { return { focus() { focused = { index, selector }; } }; },
    }));
    const root = {
      innerHTML: '',
      addEventListener(type, handler) { handlers[type] = handler; },
      querySelectorAll(selector) { return selector === '.panel' ? panels : []; },
    };
    vm.runInNewContext(readFileSync(path.join(__dirname, 'preview.js'), 'utf8'), {
      document: { getElementById: () => root },
    });
    const button = { dataset: { host: 'fixture-host', select: 'cedar' }, closest: () => panels[1] };
    handlers.click({ detail, target: { closest: () => button } });
    assert.deepEqual(focused, { index: 1, selector: '[data-select="cedar"]' });
    assert.match(root.innerHTML, /Draft for Cedar/);
  }
});

test('host-qualified selection restores the same fixture draft and rejects another host', () => {
  const preview = openPreview();
  preview.type('atlas', 'Atlas host draft');
  preview.select('cedar');
  preview.type('cedar', 'Cedar host draft');
  preview.select('atlas', 'other-host');
  assert.match(preview.root.innerHTML, /Draft for Cedar/);
  assert.doesNotMatch(preview.root.innerHTML, /Draft for Atlas/);
  preview.select('atlas', 'fixture-host');
  assert.deepEqual(preview.root.fields.map(field => field.value), Array(3).fill('Atlas host draft'));
  assert.match(preview.root.innerHTML, /Selected agent · fixture-host/);
  preview.select('cedar', 'fixture-host');
  assert.deepEqual(preview.root.fields.map(field => field.value), Array(3).fill('Cedar host draft'));
});

test('switching agents preserves separate drafts and does not change status', () => {
  const preview = openPreview();
  const fields = preview.type('atlas', 'Atlas draft <safe>');
  assert.equal(fields[1].value, 'Atlas draft <safe>');
  assert.equal(fields[2].value, 'Atlas draft <safe>');
  preview.select('cedar');
  assert.match(preview.root.innerHTML, /Draft for Cedar/);
  preview.type('cedar', 'Cedar draft');
  preview.select('atlas');
  assert.deepEqual(preview.root.fields.map(field => field.value), Array(3).fill('Atlas draft <safe>'));
  assert.doesNotMatch(preview.root.innerHTML, /Atlas draft/);
  preview.select('cedar');
  assert.deepEqual(preview.root.fields.map(field => field.value), Array(3).fill('Cedar draft'));
  for (const button of agentButtons(preview.root.innerHTML, 'cedar')) {
    assert.match(button, />Working</);
    assert.doesNotMatch(button, />Done</);
  }
  preview.select('dune');
  for (const button of agentButtons(preview.root.innerHTML, 'dune')) {
    assert.match(button, />Idle</);
    assert.doesNotMatch(button, />Done</);
  }
});
