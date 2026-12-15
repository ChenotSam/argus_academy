'use strict';

function createTimeline({ element, video, timestamp, frameTime, eventLabel, percent, updateRows }) {
  const tracks = [
    ['Kills', 'combat', ['kill']],
    ['Deaths', 'combat', ['death']],
    ['Assists', 'combat', ['assist']],
    ['Eliminations', 'combat', ['elimination']],
    ['Structures', 'structure', ['tower', 'phoenix']],
    ['Objectives', 'objective', ['gold-fury', 'fire-giant', 'pyromancer']],
    ['Match end', 'match', ['titan']]
  ].map(([name, category, types]) => ({name, category, types, visible: true}));
  const viewport = element('viewport');
  const lanes = element('lanes');
  const names = element('track-names');
  const popup = element('cluster');
  const prev = element('prev-event');
  const next = element('next-event');
  const head = document.createElement('div');
  head.id = 'playhead';
  const key = m => m.type + '/' + m.offset_ms;
  const clamp = (n, low, high) => Math.max(low, Math.min(high, n));
  const now = () => video.currentTime * 1000;
  let duration = 0, zoom = 1, candidates = [], visible = [], selected, dragging = false;
  let anchorTime = 0;
  const preRoll = element('pre-roll');
  const label = m => [frameTime(m.offset_ms), eventLabel(m), Number.isFinite(m.confidence) && percent(m.confidence)].filter(Boolean).join(' · ');

  function node(tag, text, className) {
    const el = document.createElement(tag);
    if (text != null) el.textContent = text;
    if (className) el.className = className;
    return el;
  }

  for (const track of tracks) {
    const option = node('label', track.name);
    const box = node('input');
    box.type = 'checkbox';
    box.checked = true;
    box.onchange = () => { track.visible = box.checked; draw(); };
    option.prepend(box);
    element('track-options').append(option);
  }

  function adjacent(direction) {
    // While watching the pre-roll, navigation is relative to the selected
    // marker, including when two events share a timestamp.
    const t = now();
    if (selected && t >= anchorTime - 100 && t <= selected.offset_ms + 250) {
      return visible[visible.indexOf(selected) + direction];
    }
    return direction > 0 ? visible.find(m => m.offset_ms > t + 1)
      : visible.findLast(m => m.offset_ms < t - 1);
  }

  function sync(follow) {
    if (!duration) return;
    const t = clamp(now(), 0, duration);
    const x = t / duration * lanes.clientWidth;
    head.style.left = Math.min(x, lanes.clientWidth - 2) + 'px';
    element('clock').textContent = timestamp(t) + ' / ' + timestamp(duration);
    prev.disabled = !adjacent(-1);
    next.disabled = !adjacent(1);
    if (follow && zoom > 1 && (x < viewport.scrollLeft || x > viewport.scrollLeft + viewport.clientWidth - 2)) {
      viewport.scrollLeft = x - viewport.clientWidth * 0.25;
    }
  }

  function inspect() {
    element('selection-hint').hidden = Boolean(selected);
    element('selection-hint').textContent = visible.length
      ? 'Select an event to review it, or drag across a track to seek.'
      : 'No events on the visible tracks.';
    updateRows(element('events'), selected ? [selected] : [], true);
    for (const dot of lanes.querySelectorAll('.cue')) {
      dot.setAttribute('aria-pressed', String(Boolean(selected && dot.events.includes(selected))));
    }
  }

  function choose(marker) {
    if (!marker) return;
    selected = marker;
    anchorTime = Math.max(0, marker.offset_ms - Number(preRoll.value) * 1000);
    popup.hidden = true;
    video.currentTime = anchorTime / 1000;
    inspect();
    sync(true);
  }

  // Filled silhouettes with cutouts that stay legible at timeline scale.
  const icons = {
    kill: 'M22 2L20 9L10 17L13 20L11 22L7 18L3 22L1 20L5 16L2 13L4 11L7 14L15 4Z',
    death: 'M6 17A9 9 0 1 1 18 17V22H15V19H13V22H11V19H9V22H6ZM5 11a3 3 0 1 0 6 0a3 3 0 1 0 -6 0M13 11a3 3 0 1 0 6 0a3 3 0 1 0 -6 0',
    assist: 'M8 2H16V8H22V16H16V22H8V16H2V8H8Z',
    elimination: 'M12 2a10 10 0 1 0 0 20a10 10 0 1 0 0 -20M12 5a7 7 0 1 0 0 14a7 7 0 1 0 0 -14M12 8a4 4 0 1 0 0 8a4 4 0 1 0 0 -8',
    tower: 'M3 2H7V6H10V2H14V6H17V2H21V9L18 11L20 22H14V16H10V22H4L6 11L3 9Z',
    phoenix: 'M12 22L8 16L3 13L7 12L1 8L6 9L1 2L10 8L11 12L12 5L16 4L18 7H15L14 11L23 2L20 9L23 8L17 13L21 12L16 17Z',
    'gold-fury': 'M1 3L9 6L12 2L15 6L23 3L21 9L16 10L21 11L18 15H15L12 22L9 15H6L3 11L8 10L3 9ZM9 10L12 15L15 10L12 7Z',
    'fire-giant': 'M2 16V10L5 4L7 9L12 0L16 8L20 3L22 11V16L19 15L18 22H6L5 15ZM5 10L10 12V15L5 13ZM19 10L14 12V15L19 13ZM8 17H16V19H8Z',
    pyromancer: 'M1 1Q1 8 5 11L1 10L6 16L7 19L12 23L17 19L18 16L23 10L19 11Q23 8 23 1Q20 6 15 7L12 5L9 7Q4 6 1 1ZM5 11L11 13L10 16L7 15ZM19 11L13 13L14 16L17 15ZM10 18L12 21L14 18Z',
    titan: 'M2 5L8 10L12 2L16 10L22 5L19 17H5ZM5 19H19V22H5Z'
  };

  function eventIcon(type) {
    const svg = document.createElementNS('http://www.w3.org/2000/svg', 'svg');
    svg.setAttribute('viewBox', '0 0 24 24');
    svg.setAttribute('class', 'event-icon track-' + type);
    svg.setAttribute('aria-hidden', 'true');
    const path = document.createElementNS(svg.namespaceURI, 'path');
    path.setAttribute('d', icons[type]);
    path.setAttribute('fill-rule', 'evenodd');
    svg.append(path);
    return svg;
  }

  function openGroup(dot) {
    const bounds = dot.getBoundingClientRect();
    const grid = viewport.parentElement.getBoundingClientRect();
    popup.replaceChildren(...dot.events.map(m => {
      const button = node('button', label(m));
      button.prepend(eventIcon(m.type));
      button.onclick = () => { choose(m); dot.focus({preventScroll: true}); };
      return button;
    }));
    popup.hidden = false;
    popup.style.left = clamp(bounds.left - grid.left - 60, 0, grid.width - popup.offsetWidth) + 'px';
    popup.style.bottom = Math.max(0, grid.bottom - bounds.top) + 'px';
    popup.firstChild.focus({preventScroll: true});
  }

  function draw() {
    if (!duration || !viewport.clientWidth) return;
    const scroll = viewport.scrollLeft;
    popup.hidden = true;
    const category = element('filter').value;
    const enabled = tracks.filter(track => track.visible && (category === 'all' || category === track.category));
    visible = candidates.filter(m => enabled.some(track => track.types.includes(m.type)));
    selected = selected && visible.find(m => key(m) === key(selected));
    element('count').textContent = '(' + visible.length + ')';
    names.replaceChildren(node('div', 'TIME', 'ruler-label'));
    const ruler = node('div', null, 'ruler');
    lanes.style.width = zoom * 100 + '%';
    lanes.replaceChildren(ruler);
    const width = lanes.clientWidth;
    const ticks = [1, 2, 5, 10, 15, 30, 60, 120, 300, 600, 900, 1800, 3600];
    const step = (ticks.find(seconds => seconds * 1000 * width / duration >= 78) || 3600) * 1000;
    for (let ms = 0; ms < duration; ms += step) {
      if (ms && width - ms / duration * width < 60) break;
      const tick = node('span', timestamp(ms));
      tick.style.left = ms / duration * 100 + '%';
      ruler.append(tick);
    }
    for (const track of enabled) {
      const events = visible.filter(m => track.types.includes(m.type));
      const cls = 'track-' + track.types[0];
      const title = node('div', track.name, 'track-name ' + cls);
      title.append(node('span', events.length));
      names.append(title);
      const lane = node('div', null, 'lane ' + cls);
      lanes.append(lane);
      const groups = [];
      for (const marker of events) {
        const x = clamp(marker.offset_ms / duration * width, 10, width - 10);
        const last = groups.at(-1);
        if (last && x - last.x < 21) last.events.push(marker);
        else groups.push({ x, events: [marker] });
      }
      for (const group of groups) {
        const many = group.events.length > 1;
        const type = group.events[0].type;
        const mixed = group.events.some(m => m.type !== type);
        const dot = node('button', mixed ? group.events.length : null, mixed ? 'cue multiple mixed' : 'cue');
        if (!mixed) {
          dot.append(eventIcon(type));
          if (many) dot.append(node('span', group.events.length, 'cue-count'));
        }
        dot.events = group.events;
        dot.style.left = group.x + 'px';
        dot.title = many ? group.events.length + ' nearby events · ' + timestamp(group.events[0].offset_ms)
          : label(group.events[0]);
        dot.setAttribute('aria-label', dot.title);
        dot.onclick = () => many ? openGroup(dot) : choose(group.events[0]);
        lane.append(dot);
      }
    }
    lanes.append(head);
    viewport.scrollLeft = scroll;
    inspect();
    sync(false);
  }

  function setZoom(value, pivot) {
    if (!duration) return;
    const width = viewport.clientWidth;
    const position = now() / duration * lanes.clientWidth - viewport.scrollLeft;
    const center = pivot ?? (position >= 0 && position <= width ? position : width / 2);
    const fraction = (viewport.scrollLeft + center) / lanes.clientWidth;
    zoom = clamp(value, 1, 64);
    element('zoom-fit').textContent = zoom + '×';
    element('zoom-out').disabled = zoom === 1;
    element('zoom-in').disabled = zoom === 64;
    draw();
    viewport.scrollLeft = fraction * lanes.clientWidth - center;
  }

  function seek(ms) {
    anchorTime = Infinity;
    video.currentTime = clamp(ms, 0, duration) / 1000;
    sync(true);
  }
  function scrub(e) {
    const rect = lanes.getBoundingClientRect();
    seek((e.clientX - rect.left) / rect.width * duration);
  }
  lanes.onpointerdown = e => {
    if (e.button || e.target.closest('button') || !duration) return;
    lanes.setPointerCapture(e.pointerId);
    dragging = true;
    scrub(e);
  };
  lanes.onpointermove = e => { if (dragging) scrub(e); };
  lanes.onlostpointercapture = () => { dragging = false; };
  viewport.addEventListener('wheel', e => {
    if (e.ctrlKey || e.metaKey || e.shiftKey || !e.deltaY || Math.abs(e.deltaX) > Math.abs(e.deltaY)) return;
    const target = zoom * (e.deltaY < 0 ? 2 : 0.5);
    if (target < 1 || target > 64) return;
    e.preventDefault();
    setZoom(target, e.clientX - viewport.getBoundingClientRect().left);
  }, {passive: false});
  viewport.onscroll = () => { popup.hidden = true; };
  prev.onclick = () => choose(adjacent(-1));
  next.onclick = () => choose(adjacent(1));
  element('zoom-in').onclick = () => setZoom(zoom * 2);
  element('zoom-out').onclick = () => setZoom(zoom / 2);
  element('zoom-fit').onclick = () => setZoom(1);
  video.addEventListener('timeupdate', () => sync(!video.paused && !dragging));
  video.addEventListener('seeked', () => sync(!dragging));
  video.addEventListener('loadedmetadata', () => sync(false));
  new ResizeObserver(draw).observe(viewport);

  const menu = element('track-menu');
  document.addEventListener('pointerdown', e => {
    if (!menu.contains(e.target)) menu.open = false;
    if (!popup.contains(e.target)) popup.hidden = true;
  });
  document.addEventListener('keydown', e => {
    if (e.key === 'Escape') { popup.hidden = true; menu.open = false; }
    if (element('review-page').hidden || !duration || !e.target.closest || e.altKey || e.ctrlKey || e.metaKey ||
        e.target.closest('input, select, textarea, [contenteditable], video')) return;
    switch (e.key.toLowerCase()) {
      case ' ':
        if (e.target.closest('button,summary')) return;
        if (video.paused) video.play(); else video.pause();
        break;
      case 'arrowleft': case 'arrowright': {
        const direction = e.key === 'ArrowLeft' ? -1 : 1;
        if (e.shiftKey) choose(adjacent(direction));
        else seek(now() + direction * 5000);
        break;
      }
      case '+': case '=': setZoom(zoom * 2); break;
      case '-': setZoom(zoom / 2); break;
      case 'f':
        if (document.fullscreenElement) document.exitFullscreen();
        else video.requestFullscreen();
        break;
      default: return;
    }
    e.preventDefault();
  });

  function clear() {
    duration = 0;
    selected = null;
    visible = candidates = [];
    zoom = 1;
    viewport.scrollLeft = 0;
    popup.hidden = true;
    element('editor').hidden = true;
  }
  function update(markers, ms, playable) {
    if (!playable || !(ms > 0)) return clear();
    const fresh = !duration;
    duration = ms;
    candidates = markers;
    element('editor').hidden = false;
    if (fresh) setZoom(1); else draw();
  }
  return {clear, update, seek};
}
