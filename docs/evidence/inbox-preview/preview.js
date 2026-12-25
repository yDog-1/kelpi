(() => {
  // These are presentation fixtures, not observations or a live status mapping.
  const agents = [
    { id: 'atlas', name: 'Atlas', task: 'Review the navigation', state: 'Needs you', detail: 'Fixture: a question is waiting.' },
    { id: 'birch', name: 'Birch', task: 'Write release notes', state: 'Done', detail: 'Fixture: an explicit completion was supplied.' },
    { id: 'cedar', name: 'Cedar', task: 'Explore a layout', state: 'Working', detail: 'Fixture: work is in progress.' },
    { id: 'dune', name: 'Dune', task: 'Inspect the colors', state: 'Idle', detail: 'Fixture: no work is currently reported.' },
    { id: 'elm', name: 'Elm', task: 'Check the wording', state: 'Unknown', detail: 'Fixture: state was not supplied.' },
    { id: 'fjord', name: 'Fjord', task: 'Review an old snapshot', state: 'Working', stale: true, detail: 'Fixture: the last information is stale.' },
  ];
  const host = 'fixture-host';
  const key = agent => `${host}/${agent.id}`;
  const root = document.getElementById('preview');
  const drafts = Object.fromEntries(agents.map(agent => [key(agent), '']));
  let selected = key(agents[0]);
  const status = agent => agent.stale ? 'Unknown' : agent.state;
  const escape = value => value.replace(/[&<>"']/g, character => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' })[character]);
  const badge = agent => `<span class="badge ${status(agent).toLowerCase().replace(' ', '-')}">${status(agent)}</span>${agent.stale ? '<span class="stale">Stale snapshot</span>' : ''}`;
  const item = agent => `<button type="button" class="agent ${selected === key(agent) ? 'selected' : ''}" data-host="${host}" data-select="${agent.id}" aria-pressed="${selected === key(agent)}"><span><strong>${agent.name}</strong><small>${agent.task}</small></span><span class="labels">${badge(agent)}</span></button>`;
  const editor = agent => `<section class="detail" aria-label="Selected agent"><div class="detail-heading"><div><p class="eyebrow">Selected agent · ${host}</p><h3>${agent.name}</h3></div><span class="labels">${badge(agent)}</span></div><p>${agent.detail}</p><label>Draft for ${agent.name}<textarea data-draft="${key(agent)}" rows="3" placeholder="Write a local draft">${escape(drafts[key(agent)])}</textarea></label><small>Preview only · no send action</small></section>`;
  const panel = (title, subtitle, content, agent) => `<article class="panel"><div class="panel-title"><h2>${title}</h2><p>${subtitle}</p></div>${content}${editor(agent)}</article>`;
  function render() {
    const agent = agents.find(entry => key(entry) === selected);
    const grouped = ['Needs you', 'Done', 'Working', 'Idle', 'Unknown'].map(label => `<section class="group"><h3>${label}</h3>${agents.filter(entry => status(entry) === label).map(item).join('')}</section>`).join('');
    root.innerHTML = panel('A · Priority groups', 'Scan by fixture status', grouped, agent) +
      panel('B · Compact list', 'Scan all agents in one list', `<div class="list">${agents.map(item).join('')}</div>`, agent) +
      panel('C · Status board', 'Compare status columns', `<div class="board">${grouped}</div>`, agent);
  }
  root.addEventListener('click', event => {
    const button = event.target.closest('[data-select]');
    const agent = button && button.dataset.host === host && agents.find(entry => entry.id === button.dataset.select);
    if (agent) {
      const panelIndex = Array.from(root.querySelectorAll('.panel')).indexOf(button.closest('.panel'));
      selected = key(agent);
      render();
      if (panelIndex >= 0) {
        root.querySelectorAll('.panel')[panelIndex]?.querySelector(`[data-select="${agent.id}"]`)?.focus();
      }
    }
  });
  root.addEventListener('input', event => {
    const id = event.target.dataset.draft;
    if (id && Object.hasOwn(drafts, id)) {
      drafts[id] = event.target.value;
      // Keep the other two presentations in sync without replacing the focused editor.
      root.querySelectorAll('[data-draft]').forEach(field => {
        if (field !== event.target && field.dataset.draft === id) field.value = drafts[id];
      });
    }
  });
  render();
})();
