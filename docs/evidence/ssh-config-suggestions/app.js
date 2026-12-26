'use strict';

const fileInput = document.querySelector('#config');
const status = document.querySelector('#status');
const results = document.querySelector('#results');
const fields = ['hostname', 'port', 'user'];
let generation = 0;

function clearSuggestions() {
  generation++;
  fileInput.value = '';
  results.replaceChildren();
  status.textContent = 'No file selected. You can set up a host manually instead.';
}

document.querySelector('#clear').addEventListener('click', clearSuggestions);
document.querySelector('#reset').addEventListener('click', () => {
  for (const field of fields) document.getElementById(field).value = field === 'port' ? '22' : '';
});
fileInput.addEventListener('change', async () => {
  const current = ++generation;
  results.replaceChildren();
  const file = fileInput.files[0];
  if (!file) { status.textContent = 'No file selected. You can set up a host manually instead.'; return; }
  status.textContent = 'Reading selected file…';
  try {
    if (file.size > 65536) throw new Error('too large');
    const text = await file.text();
    if (current !== generation) return;
    const entries = suggestions(text);
    if (!entries.length) {
      status.textContent = 'Suggestions unavailable: no supported entries or this file uses unsupported syntax. Set up a host manually.';
      return;
    }
    status.textContent = 'Review a suggestion or enter host details manually. Selection does not connect.';
    for (const entry of entries) {
      const button = document.createElement('button');
      button.type = 'button';
      button.className = 'suggestion';
      button.textContent = entry.alias;
      button.addEventListener('click', () => {
        for (const field of fields) document.getElementById(field).value = entry[field];
        status.textContent = entry.user
          ? 'Suggestion selected. Review the editable host details below; no connection was made.'
          : 'Suggestion selected. No username was specified; enter one below. No connection was made.';
        document.getElementById('hostname').focus();
      });
      results.append(button);
    }
  } catch {
    if (current === generation) status.textContent = 'Suggestions unavailable: the selected file could not be read. Set up a host manually.';
  } finally {
    if (current === generation) fileInput.value = '';
  }
});
