'use strict';

// This intentionally accepts a small literal subset, not OpenSSH configuration.
function suggestions(text) {
  if (text.length > 65536 || text.includes('\0')) return [];
  const lines = text.split(/\r?\n/);
  if (lines.length > 2000) return [];
  const blocks = [];
  let block = null;
  let unsafeGlobal = false;
  for (const raw of lines) {
    const line = raw.trim();
    if (!line || line.startsWith('#')) continue;
    const match = /^([A-Za-z]+)\s+([^\s#]+)\s*(?:#.*)?$/.exec(line);
    const keyword = /^([A-Za-z]+)/.exec(line)?.[1].toLowerCase();
    if (keyword === 'include' || keyword === 'match') return [];
    if (keyword === 'host') {
      if (!match || !/^[A-Za-z0-9][A-Za-z0-9._-]{0,252}$/.test(match[2])) return [];
      block = { alias: match[2], values: {}, valid: true };
      blocks.push(block);
      continue;
    }
    if (!block) { unsafeGlobal = true; continue; }
    if (!match || !['hostname', 'port', 'user'].includes(keyword) || Object.hasOwn(block.values, keyword)) {
      block.valid = false;
      continue;
    }
    block.values[keyword] = match[2];
  }
  if (unsafeGlobal || blocks.length > 200) return [];
  const literal = /^[A-Za-z0-9][A-Za-z0-9._-]{0,252}$/;
  const user = /^[A-Za-z0-9_][A-Za-z0-9._-]{0,63}$/;
  const counts = new Map();
  for (const b of blocks) if (b.alias) counts.set(b.alias.toLowerCase(), (counts.get(b.alias.toLowerCase()) || 0) + 1);
  return blocks.filter(b => {
    const v = b.values;
    return b.valid && literal.test(b.alias) && counts.get(b.alias.toLowerCase()) === 1 &&
      (!v.hostname || literal.test(v.hostname)) && (!v.user || user.test(v.user)) &&
      (!v.port || (/^[0-9]{1,5}$/.test(v.port) && Number(v.port) >= 1 && Number(v.port) <= 65535));
  }).map(b => ({ alias: b.alias, hostname: b.values.hostname || b.alias, port: b.values.port || '22', user: b.values.user || '' }));
}

if (typeof module !== 'undefined') module.exports = { suggestions };
