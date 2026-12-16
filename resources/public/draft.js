(() => {
  // Row-major order in gods.png, from https://wiki.smite2.com/w/Gods_%28SMITE_2%29
  // Each entry is [name, primary role, ...other roles] from the wiki's role categories.
  // Keep the portrait order fixed when editing roles.
  const gods = [
    ['Achilles', 'Solo', 'Jungle'], ['Agni', 'Mid'], ['Ah Puch', 'Mid'],
    ['Aladdin', 'Jungle'], ['Amaterasu', 'Solo'], ['Anhur', 'Carry'],
    ['Anubis', 'Mid'], ['Aphrodite', 'Mid', 'Support'], ['Apollo', 'Carry'],
    ['Ares', 'Support'], ['Artemis', 'Carry'], ['Artio', 'Solo', 'Support'],
    ['Athena', 'Support'], ['Atlas', 'Support'], ['Awilix', 'Jungle'],
    ['Bacchus', 'Support'], ['Baron Samedi', 'Mid', 'Support'], ['Bastet', 'Jungle'],
    ['Bellona', 'Solo'], ['Cabrakan', 'Solo', 'Support'], ['Cerberus', 'Solo', 'Support'],
    ['Cernunnos', 'Carry', 'Jungle'], ['Chaac', 'Solo'], ['Charon', 'Support'],
    ['Chiron', 'Carry'], ['Chronos', 'Mid', 'Carry'], ['Cu Chulainn', 'Solo'],
    ['Cupid', 'Carry'], ['Da Ji', 'Jungle'], ['Danzaburou', 'Carry'],
    ['Discordia', 'Mid'], ['Eset', 'Mid'], ['Fenrir', 'Jungle'],
    ['Ganesha', 'Support'], ['Geb', 'Support', 'Carry'], ['Gilgamesh', 'Solo', 'Jungle'],
    ['Guan Yu', 'Solo', 'Support'], ['Hachiman', 'Carry'], ['Hades', 'Solo'],
    ['Hecate', 'Mid'], ['Heimdallr', 'Carry'], ['Hel', 'Mid', 'Support'],
    ['Hercules', 'Solo'], ['Horus', 'Support', 'Solo'], ['Hou Yi', 'Carry'],
    ['Hua Mulan', 'Solo'], ['Hun Batz', 'Jungle'], ['Ishtar', 'Carry'],
    ['Ix Chel', 'Mid', 'Support'], ['Izanami', 'Carry'], ['Janus', 'Mid'],
    ['Jing Wei', 'Carry'], ['Jormungandr', 'Solo', 'Support'], ['Kali', 'Jungle'],
    ['Khepri', 'Support'], ['Kukulkan', 'Mid'], ['Kumbhakarna', 'Support'],
    ['Kuzenbo', 'Support'], ['Loki', 'Jungle'], ['Maman Brigitte', 'Jungle'],
    ['Medusa', 'Carry'], ['Mercury', 'Jungle'], ['Merlin', 'Mid'],
    ['Mordred', 'Solo', 'Jungle'], ['Morgan Le Fay', 'Mid'], ['Ne Zha', 'Jungle'],
    ['Neith', 'Carry', 'Mid'], ['Nemesis', 'Jungle'], ['Nike', 'Solo'],
    ['Nox', 'Mid', 'Support'], ['Nu Wa', 'Mid'], ['Nut', 'Carry', 'Mid'],
    ['Odin', 'Solo', 'Jungle'], ['Osiris', 'Solo'], ['Pele', 'Jungle'],
    ['Poseidon', 'Mid'], ['Princess Bari', 'Carry', 'Mid'], ['Ra', 'Mid'],
    ['Rama', 'Carry'], ['Ratatoskr', 'Jungle'], ['Ravana', 'Jungle'],
    ['Scylla', 'Mid'], ['Sobek', 'Support'], ['Sol', 'Mid', 'Carry'],
    ['Sun Wukong', 'Solo'], ['Susano', 'Jungle'], ['Sylvanus', 'Support'],
    ['Thanatos', 'Jungle'], ['The Morrigan', 'Mid'], ['Thor', 'Jungle', 'Solo'],
    ['Tsukuyomi', 'Jungle'], ['Ullr', 'Carry'], ['Vulcan', 'Mid'],
    ['Xbalanque', 'Carry'], ['Xing Tian', 'Support', 'Solo'], ['Yemoja', 'Support'],
    ['Ymir', 'Support'], ['Zeus', 'Mid'],
  ];
  const turns = [...'OCOCOC' + 'OCCOOC' + 'COOC'].map((side, index) => ({
    side: side === 'O' ? 'Order' : 'Chaos',
    action: index < 6 ? 'Ban' : 'Pick'
  }));
  const key = name => name.normalize('NFD').toLowerCase().replace(/[^\p{L}\p{N}]/gu, '');
  const history = [];
  const games = [];
  const gameSize = 10;
  const unavailable = () => new Set([...history, ...games.flat()].map(key));

  function nextFearlessGroup(groups, current) {
    const start = groups.indexOf(current) + 1;
    for (let offset = 0; offset < groups.length; offset++) {
      const group = groups[(start + offset) % groups.length];
      if (group.length < gameSize) return group;
    }
    return null;
  }

  function nextGame() {
    if (history.length !== turns.length) return false;
    games.push(history.filter((_, i) => turns[i].action === 'Ban'));
    history.length = 0;
    return true;
  }

  function selectGod(name, game = null) {
    const target = game ?? history;
    if (!key(name) || unavailable().has(key(name))) return false;
    if (game ? !games.includes(game) || game.length >= gameSize : !turns[history.length]) return false;
    target.push(name);
    return true;
  }

  const portraits = new Map(gods.map(([name], i) => [key(name), i]));
  if (typeof module !== 'undefined') {
    module.exports = {gods, portraits, key, turns, history, selectGod, games, nextGame, nextFearlessGroup};
    return;
  }

  const get = id => document.getElementById('draft-' + id);
  const search = get('search');
  const slots = [];
  let editing = null;
  let role = 'All';

  function portrait(name) {
    const icon = document.createElement('span');
    icon.className = 'draft-icon';
    const i = portraits.get(key(name));
    if (i === undefined) icon.textContent = name.slice(0, 2);
    else icon.style.backgroundPosition = `${i % 10 / 9 * 100}% ${Math.floor(i / 10) / 9 * 100}%`;
    return icon;
  }

  for (const side of ['Order', 'Chaos']) {
    const team = document.createElement('div');
    team.className = 'draft-team';
    const heading = document.createElement('h3');
    heading.textContent = side;
    const bans = document.createElement('div');
    bans.className = 'draft-bans';
    team.append(heading, bans);
    const counts = {Ban: 0, Pick: 0};
    turns.forEach(({side: owner, action}, i) => {
      if (owner !== side) return;
      const slot = document.createElement('div');
      slot.className = 'draft-slot';
      const label = document.createElement('small');
      label.textContent = action + ' ' + ++counts[action];
      const value = document.createElement('strong');
      slot.append(label, value);
      slots[i] = slot;
      (action === 'Ban' ? bans : team).append(slot);
    });
    get('board').append(team);
  }

  function renderSeries() {
    const series = get('series');
    series.replaceChildren();
    games.forEach((game, index) => {
      const row = document.createElement('div');
      row.className = 'fearless-row';
      const edit = document.createElement('button');
      edit.textContent = `Game ${index + 1} · ${game.length}/${gameSize}`;
      edit.setAttribute('aria-pressed', String(game === editing));
      edit.onclick = () => startEditing(game === editing ? null : game);
      const rack = document.createElement('div');
      rack.className = 'fearless-rack';
      for (let i = 0; i < gameSize; i++) {
        const slot = document.createElement('button');
        const name = game[i];
        slot.title = name ? `Remove ${name}` : `Add a ban from game ${index + 1}`;
        slot.setAttribute('aria-label', slot.title);
        slot.append(name ? portrait(name) : '+');
        slot.onclick = () => {
          if (name) game.splice(i, 1);
          startEditing(game);
        };
        rack.append(slot);
      }
      const remove = document.createElement('button');
      remove.textContent = 'Remove';
      remove.onclick = () => {
        if (game.length && !confirm(`Remove all fearless bans from game ${index + 1}?`)) return;
        games.splice(index, 1);
        startEditing(null);
      };
      row.append(edit, rack, remove);
      series.append(row);
    });
  }

  function startEditing(game) {
    editing = game;
    setRole('All');
    search.value = '';
    render();
    if (game) get('series').children[games.indexOf(game)].scrollIntoView({block: 'nearest'});
  }

  function options() {
    const list = get('options');
    if (editing?.length === gameSize) {
      list.textContent = 'All ten slots are full. Remove a ban or finish editing.';
      get('count').textContent = '';
      return;
    }
    list.replaceChildren();
    const name = search.value.trim();
    const query = key(name);
    const used = unavailable();
    function choice(god) {
      const button = document.createElement('button');
      button.title = god;
      button.append(portrait(god), god);
      button.onclick = () => {
        if (!selectGod(god, editing)) return;
        if (editing?.length === gameSize) return startEditing(nextFearlessGroup(games, editing));
        search.value = '';
        render();
      };
      list.append(button);
    }
    for (const [god, ...roles] of gods) {
      if ((role === 'All' || roles.includes(role)) && key(god).includes(query) && !used.has(key(god))) choice(god);
    }
    get('count').textContent = `${list.childElementCount} of ${gods.length} gods`;
    if (query && !used.has(query) && !portraits.has(query)) choice(name);
    if (!list.childElementCount) list.textContent = 'No available gods match.';
  }

  function setRole(filter) {
    role = filter;
    for (const item of get('roles').children) item.setAttribute('aria-pressed', String(item.textContent === role));
  }

  for (const filter of ['All', 'Solo', 'Jungle', 'Mid', 'Carry', 'Support']) {
    const button = document.createElement('button');
    button.textContent = filter;
    button.setAttribute('aria-pressed', String(role === filter));
    button.onclick = () => {
      setRole(filter);
      options();
    };
    get('roles').append(button);
  }

  function render() {
    const next = turns[history.length];
    renderSeries();
    const current = `Game ${games.length + 1}`;
    get('turn').textContent = editing
      ? `Game ${games.indexOf(editing) + 1} · Click a god to add a fearless ban (${editing.length}/${gameSize})`
      : next ? `${current} · Turn ${history.length + 1} of ${turns.length} · ${next.side} to ${next.action.toLowerCase()}`
        : `${current} · Draft complete`;
    slots.forEach((slot, i) => {
      const active = !editing && i === history.length;
      slot.classList.toggle('current', active);
      slot.querySelector('.draft-icon')?.remove();
      slot.querySelector('strong').textContent = history[i] ?? (active ? 'Up next' : '');
      if (history[i]) slot.prepend(portrait(history[i]));
    });
    get('done').hidden = !editing;
    get('clear').hidden = !games.length;
    get('next').hidden = !!next || !!editing;
    get('undo').disabled = !(editing ?? history).length;
    get('reset').disabled = !history.length || !!editing;
    get('pool').hidden = !next && !editing;
    get('board').classList.toggle('complete', get('pool').hidden);
    if (!get('pool').hidden) options();
  }

  get('add').onclick = () => {
    games.push([]);
    startEditing(editing && editing.length < gameSize ? editing : games.at(-1));
  };
  get('done').onclick = () => startEditing(null);
  get('next').onclick = () => {
    if (nextGame()) startEditing(null);
  };
  get('clear').onclick = () => {
    if (!confirm('Clear this draft and all fearless bans?')) return;
    games.length = history.length = 0;
    startEditing(null);
  };
  search.oninput = options;
  get('undo').onclick = () => { (editing ?? history).pop(); render(); };
  get('reset').onclick = () => {
    if (confirm('Restart this game and keep previous fearless bans?')) {
      history.length = 0;
      startEditing(null);
    }
  };
  render();
})();
