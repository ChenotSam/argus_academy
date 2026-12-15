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

  function select(tile) {
    selected?.setAttribute('aria-pressed', 'false');
    selected = tile;
    selected?.setAttribute('aria-pressed', 'true');
    help.textContent = selected ? `Choose a tier for ${selected.title} or select Unranked.` : instructions;
  }

  function place(tile, row) {
    const portraits = row.querySelector('.tier-portraits');
    const next = Array.from(portraits.children)
      .find(other => other.title.localeCompare(tile.title, 'en') > 0);
    portraits.insertBefore(tile, next || null);
    tile.hidden = false;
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
    return {tiers, ranks: rankings()};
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
    place(tile, row);
    select(null);
    filterPool();
    (tile.hidden ? pool.querySelector('.tier-label') : tile).focus({preventScroll: true});
    saveDraft();
  }

  function createRow(name) {
    const row = document.createElement('div');
    row.className = 'tier-row';
    row.setAttribute('role', 'group');
    row.setAttribute('aria-label', name);
    const label = document.createElement('button');
    label.textContent = name;
    label.className = 'tier-label';
    const portraits = document.createElement('div');
    portraits.className = 'tier-portraits';
    row.append(label, portraits);
    row.onclick = event => {
      if (!event.target.closest('.god-tile, .role-filters, .tier-rename')) move(selected, row);
    };
    row.ondragover = event => {
      if (!dragged) return;
      event.preventDefault();
      row.classList.add('drop-target');
    };
    row.ondragleave = event => {
      if (!row.contains(event.relatedTarget)) row.classList.remove('drop-target');
    };
    row.ondrop = event => {
      event.preventDefault();
      row.classList.remove('drop-target');
      move(dragged, row);
    };
    return row;
  }

  function addTier({id, label}) {
    const row = createRow(label);
    const caption = document.createElement('div');
    caption.className = 'tier-caption';
    const rename = document.createElement('button');
    rename.className = 'tier-rename';
    rename.textContent = 'Rename';
    rename.onclick = () => editTier(id);
    row.prepend(caption);
    caption.append(row.querySelector('.tier-label'), rename);
    setTierLabel(row, label);
    board.insertBefore(row, pool);
    rows.set(id, row);
    return row;
  }

  function setTierLabel(row, label) {
    row.setAttribute('aria-label', label);
    row.querySelector('.tier-label').textContent = label;
    row.querySelector('.tier-rename').setAttribute('aria-label', `Rename tier ${label}`);
  }

  const pool = createRow('Unranked');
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

  function applyRanks(ranks, tiles = board.querySelectorAll('.god-tile')) {
    for (const tile of tiles) {
      place(tile, rows.get(ranks?.[tile.title]) || pool);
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
    applyRanks(state?.ranks ?? state, tiles);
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
    tile.onclick = () => select(selected === tile ? null : tile);
    tile.draggable = true;
    tile.ondragstart = event => {
      dragged = tile;
      event.dataTransfer.setData('text/plain', name);
      event.dataTransfer.effectAllowed = 'move';
    };
    tile.ondragend = () => {
      dragged = null;
      board.querySelector('.drop-target')?.classList.remove('drop-target');
    };
    poolPortraits.append(tile);
  }
  restore(draft);

  const editor = document.getElementById('tier-editor');
  const labelInput = document.getElementById('tier-label-input');
  let editingTier;

  function editTier(id) {
    editingTier = id;
    const row = rows.get(id);
    document.getElementById('tier-editor-title').textContent = row ? 'Rename tier' : 'Add tier';
    labelInput.value = row?.getAttribute('aria-label') ?? '';
    labelInput.setCustomValidity('');
    editor.showModal();
    labelInput.select();
  }

  document.getElementById('tier-add').onclick = () => editTier();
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
    const row = rows.get(editingTier);
    if (row) {
      setTierLabel(row, label);
      editor.close();
      saveDraft(`Renamed tier to “${label}”.`);
    } else {
      const added = addTier({id: crypto.randomUUID(), label});
      editor.close();
      added.querySelector('.tier-label').focus();
      saveDraft(`Added tier “${label}”.`);
    }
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
