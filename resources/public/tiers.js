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
  const board = document.getElementById('tier-board');
  const help = document.getElementById('tier-help');
  const status = document.getElementById('tier-status');
  const nameInput = document.getElementById('tier-name');
  const savesSelect = document.getElementById('tier-saves');
  const loadButton = document.getElementById('tier-load');
  const exportButton = document.getElementById('tier-export');
  const instructions = help.textContent;
  const defaultTiers = ['S', 'A', 'B', 'C', 'D', 'F'].map(id => ({id, label: id}));
  const rows = new Map();
  const draftKey = 'argus.godTiers';
  const savesKey = 'argus.namedGodTiers';
  let selected;
  let dragged;
  let swapTarget;

  function select(tile) {
    selected?.setAttribute('aria-pressed', 'false');
    selected = tile;
    selected?.setAttribute('aria-pressed', 'true');
    for (const label of board.querySelectorAll('input.tier-label')) {
      label.readOnly = Boolean(selected);
    }
    if (!selected) {
      help.textContent = instructions;
    } else if (pool.contains(selected)) {
      help.textContent = `Choose a tier for ${selected.title}.`;
    } else {
      help.textContent = `Choose a tier for ${selected.title}, or select another god in the same tier to swap.`;
    }
  }

  function place(tile, row) {
    const portraits = row.querySelector('.tier-portraits');
    const existing = Array.from(portraits.children);
    const alphabetical = existing.every((god, index) =>
      index === 0 || existing[index - 1].title.localeCompare(god.title, 'en') <= 0);
    const next = alphabetical && existing.find(god => god.title.localeCompare(tile.title, 'en') > 0);
    portraits.insertBefore(tile, next || null);
    tile.hidden = false;
  }

  function canSwap(first, second) {
    return first && second && first !== second &&
      first.parentElement === second.parentElement && !pool.contains(first);
  }

  function swap(first, second) {
    const marker = document.createComment('');
    first.replaceWith(marker);
    second.replaceWith(first);
    marker.replaceWith(second);
    select(null);
    first.focus({preventScroll: true});
    saveDraft();
  }

  function highlightSwap(tile) {
    swapTarget?.classList.remove('swap-target');
    swapTarget = tile;
    swapTarget?.classList.add('swap-target');
  }

  function rankings() {
    const ranks = {};
    for (const [id, row] of rows) {
      for (const tile of row.querySelectorAll('.god-tile')) ranks[tile.title] = id;
    }
    return ranks;
  }

  function readStorage(key) {
    try {
      return JSON.parse(localStorage.getItem(key));
    } catch {
      return null;
    }
  }

  function snapshot() {
    const tiers = Array.from(rows, ([id, row]) => ({id, label: row.getAttribute('aria-label')}));
    const ranks = rankings();
    return {tiers, ranks, order: Object.keys(ranks)};
  }

  function saveDraft(message = '') {
    try {
      localStorage.setItem(draftKey, JSON.stringify({name: nameInput.value.trim(), ...snapshot()}));
      status.textContent = message;
    } catch {
      status.textContent = `${message} The current board could not be autosaved.`.trim();
    }
  }

  function move(tile, row) {
    if (!tile) return;
    if (tile.closest('.tier-row') !== row) place(tile, row);
    select(null);
    filterPool();
    (tile.hidden ? pool.querySelector('.tier-label') : tile).focus({preventScroll: true});
    saveDraft();
  }

  function createRow(name, label) {
    const row = document.createElement('div');
    row.className = 'tier-row';
    row.setAttribute('role', 'group');
    row.setAttribute('aria-label', name);
    label.className = 'tier-label';
    const portraits = document.createElement('div');
    portraits.className = 'tier-portraits';
    row.append(label, portraits);
    row.onclick = event => {
      if (!event.target.closest('.god-tile, .role-filters')) move(selected, row);
    };
    row.ondragover = event => {
      if (!dragged) return;
      event.preventDefault();
      row.classList.add('drop-target');
      const target = event.target?.closest('.god-tile');
      highlightSwap(canSwap(dragged, target) ? target : null);
    };
    row.ondragleave = event => {
      if (!row.contains(event.relatedTarget)) {
        row.classList.remove('drop-target');
        highlightSwap(null);
      }
    };
    row.ondrop = event => {
      event.preventDefault();
      row.classList.remove('drop-target');
      highlightSwap(null);
      const tile = dragged;
      dragged = null;
      const target = event.target?.closest('.god-tile');
      if (canSwap(tile, target)) swap(tile, target);
      else move(tile, row);
    };
    return row;
  }

  function addTier({id, label: name}) {
    const label = document.createElement('input');
    label.type = 'text';
    label.value = name;
    label.title = name;
    label.maxLength = 32;
    label.readOnly = Boolean(selected);
    label.setAttribute('aria-label', 'Tier name');
    const row = createRow(name, label);
    label.onblur = () => {
      const previous = row.getAttribute('aria-label');
      label.value = label.value.trim() || previous;
      if (label.value === previous) return;
      label.title = label.value;
      row.setAttribute('aria-label', label.value);
      saveDraft();
    };
    label.onkeydown = event => {
      if (event.isComposing) return;
      if (event.key === 'Enter') {
        event.preventDefault();
        if (selected) move(selected, row);
        else label.blur();
      } else if (event.key === 'Escape') {
        label.value = row.getAttribute('aria-label');
        label.blur();
      }
    };
    board.insertBefore(row, pool);
    rows.set(id, row);
    return row;
  }

  const poolLabel = document.createElement('button');
  poolLabel.textContent = 'Unranked';
  const pool = createRow('Unranked', poolLabel);
  pool.classList.add('tier-pool');
  board.append(pool);
  const filters = document.createElement('div');
  filters.className = 'role-filters';
  filters.setAttribute('role', 'group');
  filters.setAttribute('aria-label', 'Filter unranked gods by role');
  pool.insertBefore(filters, pool.querySelector('.tier-portraits'));
  let activeRole = 'All';

  function filterPool() {
    for (const tile of pool.querySelectorAll('.god-tile')) {
      tile.hidden = activeRole !== 'All' && !tile.dataset.roles.split(' ').includes(activeRole);
    }
    for (const button of filters.children) {
      button.setAttribute('aria-pressed', String(button.textContent === activeRole));
    }
  }

  for (const role of ['All', 'Solo', 'Jungle', 'Mid', 'Carry', 'Support']) {
    const button = document.createElement('button');
    button.textContent = role;
    button.onclick = () => {
      activeRole = role;
      filterPool();
      if (selected?.hidden) select(null);
    };
    filters.append(button);
  }

  function applyRanks(ranks, tiles = board.querySelectorAll('.god-tile'), order = []) {
    const byName = new Map(Array.from(tiles)
      .sort((a, b) => a.title.localeCompare(b.title, 'en'))
      .map(tile => [tile.title, tile]));
    for (const name of new Set([...order, ...byName.keys()])) {
      const tile = byName.get(name);
      if (!tile) continue;
      const row = rows.get(ranks?.[name]) || pool;
      row.querySelector('.tier-portraits').append(tile);
      tile.hidden = false;
    }
    select(null);
    filterPool();
  }

  function restore(state) {
    const tiles = board.querySelectorAll('.god-tile');
    for (const row of rows.values()) row.remove();
    rows.clear();
    for (const tier of state?.tiers ?? defaultTiers) addTier(tier);
    // Earlier saves stored ranks without custom tier definitions.
    applyRanks(state?.ranks ?? state, tiles, state?.order);
  }

  const draft = readStorage(draftKey);
  nameInput.value = draft?.name ?? '';
  const poolPortraits = pool.querySelector('.tier-portraits');
  for (const [index, [name, ...roles]] of gods.entries()) {
    const tile = document.createElement('button');
    tile.className = 'god-tile';
    tile.title = name;
    tile.dataset.portrait = index;
    tile.dataset.roles = roles.join(' ');
    tile.setAttribute('aria-label', name);
    tile.setAttribute('aria-pressed', 'false');
    tile.style.backgroundPosition = `${index % 10 / 9 * 100}% ${Math.floor(index / 10) / 9 * 100}%`;
    tile.onclick = () => {
      if (canSwap(selected, tile)) swap(selected, tile);
      else select(selected === tile ? null : tile);
    };
    tile.draggable = true;
    tile.ondragstart = event => {
      dragged = tile;
      event.dataTransfer.setData('text/plain', name);
      event.dataTransfer.effectAllowed = 'move';
    };
    tile.ondragend = () => {
      dragged = null;
      highlightSwap(null);
      board.querySelector('.drop-target')?.classList.remove('drop-target');
    };
    poolPortraits.append(tile);
  }
  restore(draft);

  const editor = document.getElementById('tier-editor');
  const labelInput = document.getElementById('tier-label-input');

  document.getElementById('tier-add').onclick = () => {
    labelInput.value = '';
    labelInput.setCustomValidity('');
    editor.showModal();
  };
  document.getElementById('tier-editor-cancel').onclick = () => editor.close();
  labelInput.oninput = () => labelInput.setCustomValidity('');
  document.getElementById('tier-editor-form').onsubmit = event => {
    event.preventDefault();
    const label = labelInput.value.trim();
    if (!label) {
      labelInput.setCustomValidity('Enter a tier name.');
      labelInput.reportValidity();
      return;
    }
    const added = addTier({id: crypto.randomUUID(), label});
    editor.close();
    added.querySelector('.tier-label').focus();
    saveDraft(`Added tier “${label}”.`);
  };

  function showSaves(saves, selectedName = '') {
    savesSelect.replaceChildren(new Option('Choose a saved list', ''));
    for (const name of Object.keys(saves).sort((a, b) => a.localeCompare(b))) {
      savesSelect.add(new Option(name, name));
    }
    savesSelect.value = Object.hasOwn(saves, selectedName) ? selectedName : '';
    savesSelect.onchange();
  }

  savesSelect.onchange = () => {
    loadButton.disabled = !savesSelect.value;
  };
  showSaves(readStorage(savesKey) ?? {}, nameInput.value);

  document.getElementById('tier-save-form').onsubmit = event => {
    event.preventDefault();
    const name = nameInput.value.trim();
    if (!name) {
      status.textContent = 'Enter a name for your tier list.';
      nameInput.focus();
      return;
    }
    const saves = readStorage(savesKey) ?? {};
    if (Object.hasOwn(saves, name) && !window.confirm(`Replace the saved list “${name}”?`)) return;
    const updated = {...saves, [name]: snapshot()};
    try {
      localStorage.setItem(savesKey, JSON.stringify(updated));
    } catch {
      status.textContent = 'Could not save the list in this browser.';
      return;
    }
    nameInput.value = name;
    showSaves(updated, name);
    saveDraft(`Saved “${name}” in this browser.`);
  };

  loadButton.onclick = () => {
    const name = savesSelect.value;
    const saves = readStorage(savesKey) ?? {};
    if (!Object.hasOwn(saves, name)) {
      showSaves(saves);
      status.textContent = 'This saved list is unavailable.';
      return;
    }
    nameInput.value = name;
    restore(saves[name]);
    saveDraft(`Loaded “${name}”.`);
  };

  document.getElementById('tier-reset').onclick = () => {
    if (Object.keys(rankings()).length && !window.confirm('Move all gods back to Unranked?')) return;
    nameInput.value = '';
    savesSelect.value = '';
    savesSelect.onchange();
    activeRole = 'All';
    applyRanks({});
    saveDraft('All gods moved to Unranked.');
  };

  exportButton.onclick = async () => {
    exportButton.disabled = true;
    try {
      const title = nameInput.value.trim() || 'SMITE 2 God Tier List';
      const exportRows = Array.from(rows.values(), row => ({
        label: row.getAttribute('aria-label'),
        color: getComputedStyle(row.querySelector('.tier-label')).backgroundColor,
        portraits: Array.from(row.querySelectorAll('.god-tile'), tile => Number(tile.dataset.portrait)),
      }));
      const blob = await renderExport(title, exportRows);
      const url = URL.createObjectURL(blob);
      const download = document.createElement('a');
      download.href = url;
      download.download = `${title.replace(/[<>:"/\\|?*]/g, '-').replace(/\.+$/, '') || 'tier-list'}.png`;
      download.click();
      setTimeout(() => URL.revokeObjectURL(url), 1000);
      status.textContent = 'Tier list PNG ready to download.';
    } catch {
      status.textContent = 'Could not export the tier list as a PNG.';
    } finally {
      exportButton.disabled = false;
    }
  };

  async function renderExport(title, exportRows) {
    const sheet = new Image();
    sheet.src = '/gods.png';
    await sheet.decode();

    const canvas = document.createElement('canvas');
    const tileSize = 70;
    const gap = 4;
    const padding = 16;
    const headingHeight = 56;
    const columns = 12;
    const step = tileSize + gap;
    const context = canvas.getContext('2d');
    const labelFont = 'bold 20px system-ui, sans-serif';
    context.font = labelFont;
    const labelWidth = exportRows.reduce((width, {label}) =>
      Math.max(width, Math.ceil(context.measureText(label).width) + 24), tileSize);
    const rowWidth = labelWidth + columns * step;
    const rowHeights = exportRows.map(({portraits}) => Math.max(1, Math.ceil(portraits.length / columns)) * step);
    canvas.width = rowWidth + padding * 2;
    canvas.height = headingHeight + rowHeights.reduce((sum, height) => sum + height, 0) + padding;

    context.fillStyle = '#151719';
    context.fillRect(0, 0, canvas.width, canvas.height);
    context.fillStyle = '#f4efe6';
    context.font = 'bold 26px system-ui, sans-serif';
    context.textBaseline = 'middle';
    context.fillText(title, padding, headingHeight / 2, rowWidth);

    context.font = labelFont;
    context.textAlign = 'center';
    let top = headingHeight;
    exportRows.forEach(({label, color, portraits}, index) => {
      const height = rowHeights[index] - gap;
      context.fillStyle = '#222528';
      context.fillRect(padding, top, rowWidth, height);
      context.fillStyle = color;
      context.fillRect(padding, top, labelWidth, height);
      context.fillStyle = '#151719';
      context.fillText(label, padding + labelWidth / 2, top + height / 2);
      portraits.forEach((portrait, position) => {
        const x = padding + labelWidth + gap + position % columns * step;
        const y = top + Math.floor(position / columns) * step;
        context.drawImage(sheet, portrait % 10 * tileSize, Math.floor(portrait / 10) * tileSize,
          tileSize, tileSize, x, y, tileSize, tileSize);
      });
      top += rowHeights[index];
    });
    return new Promise((resolve, reject) => {
      canvas.toBlob(blob => {
        if (blob) resolve(blob);
        else reject(new Error('PNG encoding failed'));
      }, 'image/png');
    });
  }
})();
