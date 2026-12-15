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

  function openGroup(dot) {
    const bounds = dot.getBoundingClientRect();
    const grid = viewport.parentElement.getBoundingClientRect();
    popup.replaceChildren(...dot.events.map(m => {
      const button = node('button', label(m));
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
        const dot = node('button', many ? group.events.length : '', many ? 'cue multiple' : 'cue');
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
    if (!duration || !e.target.closest || e.altKey || e.ctrlKey || e.metaKey ||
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
  return {clear, update};
}
