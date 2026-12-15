'use strict';

const element = (id) => document.getElementById(id);
const video = element('video');
const filter = element('filter');
const labels = {
  paused: 'Game paused', elimination: 'Elimination', kill: 'Kill', death: 'Death', assist: 'Assist', tower: 'Tower destroyed',
  titan: 'Titan destroyed', phoenix: 'Phoenix destroyed', 'gold-fury': 'Gold Fury secured',
  'fire-giant': 'Fire Giant secured', pyromancer: 'Pyromancer secured'
};
const categories = {
  elimination: 'combat', kill: 'combat', death: 'combat', assist: 'combat', tower: 'structure',
  titan: 'match', phoenix: 'structure', 'gold-fury': 'objective', 'fire-giant': 'objective', pyromancer: 'objective'
};

let selectedId;
let libraryOpen = true;
let activePage = 'library';
let libraryOrigin = "all";
let model;
let priorLibrary;
let priorReview;
let reviewId;

function timestamp(milliseconds) {
  const seconds = Math.floor(milliseconds / 1000);
  const hours = Math.floor(seconds / 3600);
  const minutes = String(Math.floor(seconds / 60) % 60).padStart(2, '0');
  const remainder = String(seconds % 60).padStart(2, '0');
  return hours ? `${hours}:${minutes}:${remainder}` : `${minutes}:${remainder}`;
}

function eventLabel(marker) {
  const label = marker.variant && marker.variant !== 'gold'
    ? `${marker.variant[0].toUpperCase()}${marker.variant.slice(1)} Fury secured`
    : labels[marker.type];
  const details = [marker.first_blood && "First Blood", marker.team, marker.lane && `${marker.lane} lane`, marker.tier && `tier ${marker.tier}`].filter(Boolean);
  return details.length ? `${label} · ${details.join(', ')}` : label;
}

function percent(score) {
  return (100 * score).toFixed(1) + '%';
}

function frameTime(ms) {
  return timestamp(ms) + '.' + String(ms % 1000).padStart(3, '0');
}

function eventButton(marker, playable) {
  const button = document.createElement('button');
  const time = document.createElement('time');
  time.textContent = frameTime(marker.offset_ms);
  button.disabled = !playable;
  button.append(time, eventLabel(marker));
  if (Number.isFinite(marker.confidence)) {
    const score = document.createElement('span');
    score.className = 'model-score';
    score.textContent = percent(marker.confidence);
    score.title = 'Score for this prediction, not measured accuracy';
    button.append(score);
  }
  button.onclick = () => { video.currentTime = marker.offset_ms / 1000; };
  return button;
}

function eventRow(first, playable) {
  const item = document.createElement('li');
  const group = [first, ...(first.suppressed || [])];
  item.append(eventButton(first, playable));
  if (group.length === 1 && !first.scores) return item;

  const details = document.createElement('details');
  const summary = document.createElement('summary');
  summary.textContent = group.length > 1
    ? `Review ${group.length - 1} suppressed during the ${timestamp(first.respawn_seconds * 1000)} respawn timer`
    : 'Compare frame scores';
  details.append(summary);
  for (const marker of group) {
    if (marker !== first) details.append(eventButton(marker, playable));
    if (!marker.scores) continue;
    const caption = document.createElement('p');
    caption.textContent = `Frame ${frameTime(marker.score_offset_ms)} · Threshold ${percent(marker.threshold)}`;
    const list = document.createElement('dl');
    for (const [key, score] of Object.entries(marker.scores).sort((a, b) => b[1] - a[1])) {
      const term = document.createElement('dt');
      const value = document.createElement('dd');
      term.textContent = key === 'first_blood' ? 'First Blood' : labels[key.replaceAll('_', '-')] || key;
      value.textContent = percent(score);
      if (score >= marker.threshold) value.className = 'model-score';
      list.append(term, value);
    }
    details.append(caption, list);
  }
  item.append(details);
  return item;
}

// Keep unchanged rows mounted while later events arrive, including focused
// seek buttons and open score comparisons.
function updateRows(list, markers, playable, reasons) {
  const existing = new Map(Array.from(list.children, row => [row.dataset.key, row]));
  const keys = new Set(markers.map(marker => marker.offset_ms + '/' + marker.type));
  for (const [key, row] of existing) if (!keys.has(key)) row.remove();
  markers.forEach((marker, index) => {
    const key = marker.offset_ms + '/' + marker.type;
    const reason = reasons?.[marker.reason];
    const signature = JSON.stringify([marker, playable, reason]);
    let row = existing.get(key);
    if (row?.dataset.signature !== signature) {
      const open = row?.querySelector('details')?.open;
      const next = eventRow(marker, playable);
      next.dataset.key = key;
      next.dataset.signature = signature;
      if (reason) {
        const caption = document.createElement('small');
        caption.textContent = reason;
        next.prepend(caption);
      }
      if (open && next.querySelector('details')) next.querySelector('details').open = true;
      if (row) row.replaceWith(next);
      row = next;
    }
    if (list.children[index] !== row) list.insertBefore(row, list.children[index] || null);
  });
}

function renderProgress(match) {
  const progress = match.progress;
  element('processing').hidden = !progress;
  if (!progress) return;
  const { stage, duration_ms, position_ms, elapsed_ms, remaining_ms, stale } = progress;
  const converting = stage === 'conversion';
  element('stage').textContent = converting ? 'Preparing playback'
    : `Analyzing match · ${progress.requests || 0} checked · ${progress.cached || 0} reused`;
  const bar = element('stage-progress');
  bar.max = duration_ms || 1;
  bar.value = position_ms;
  element('percent').textContent = Math.floor(100 * bar.value / bar.max) + '%';
  element('position').textContent = `${timestamp(position_ms)} of ${timestamp(duration_ms)}`;
  element('elapsed').textContent = `${timestamp(elapsed_ms)} elapsed`;
  let estimate = 'Measuring processing speed…';
  if (stale) estimate = 'Waiting for a progress update…';
  else if (position_ms >= duration_ms) estimate = 'Finishing this step…';
  else if (remaining_ms != null) {
    const minutes = Math.round(remaining_ms / 60000);
    const time = remaining_ms < 60000 ? 'Less than a minute'
      : `About ${minutes} min`;
    estimate = time + (converting ? ' left for playback preparation.' : ' left for analysis.');
  }
  element('estimate').textContent = estimate + (converting ? ' Event scanning follows.' : '');
}

const matchStates = {
  starting: 'Starting recording', recording: 'Recording', stopping: 'Saving recording',
  queued: 'Queued', processing: 'Analyzing', ready: 'Ready', error: 'Needs attention'
};

function displayTitle(match) {
  return match.title || (match.origin === 'recorded' ? 'SMITE 2 recording' : 'Imported match');
}

function matchCard(match) {
  const item = document.createElement('li');
  const button = document.createElement('button');
  button.className = 'match-card';
  button.dataset.matchId = match.id;
  button.onclick = () => {
    selectedId = match.id;
    libraryOpen = false;
    render();
    element('match-title').focus();
  };
  const preview = document.createElement('span');
  preview.className = 'match-preview';
  if (match.thumbnail?.url) {
    const image = document.createElement('img');
    image.loading = 'lazy';
    image.decoding = 'async';
    image.alt = '';
    image.onerror = () => { image.hidden = true; };
    image.src = match.thumbnail.url;
    preview.append(image);
  }
  const icon = document.createElement('span');
  icon.className = 'match-play';
  icon.setAttribute('aria-hidden', 'true');
  preview.append(icon);
  if (match.duration_ms > 0) {
    const duration = document.createElement('span');
    duration.className = 'match-duration';
    duration.textContent = timestamp(match.duration_ms);
    preview.append(duration);
  }
  const info = document.createElement('span');
  info.className = 'match-info';
  const title = document.createElement('strong');
  title.textContent = displayTitle(match);
  title.title = title.textContent;
  const meta = document.createElement('span');
  meta.className = 'match-meta';
  const date = new Date(match.created).toLocaleDateString(undefined, { dateStyle: 'medium' });
  meta.textContent = [date, match.state === 'ready' ? null : matchStates[match.state]].filter(Boolean).join(' · ');
  info.append(title, meta);
  if (match.thumbnail?.event) {
    const moment = document.createElement('span');
    moment.className = 'match-moment';
    moment.textContent = `${timestamp(match.thumbnail.offset_ms)} · ${eventLabel(match.thumbnail.event)}`;
    info.append(moment);
  }
  button.append(preview, info);
  item.append(button);
  return item;
}

function renderLibrary(matches) {
  const visible = libraryOrigin === 'all' ? matches : matches.filter(match => match.origin === libraryOrigin);
  const key = JSON.stringify([libraryOrigin, matches.length, visible.map(match =>
    [match.id, match.title, match.origin, match.state, match.created, match.duration_ms, match.thumbnail])]);
  if (priorLibrary === key) return;
  priorLibrary = key;
  const focused = document.activeElement?.dataset.matchId;
  element('matches').replaceChildren(...visible.map(matchCard));
  if (focused) {
    Array.from(element('matches').querySelectorAll('.match-card'))
      .find(card => card.dataset.matchId === focused)?.focus({ preventScroll: true });
  }
  const empty = element('empty');
  empty.hidden = visible.length > 0;
  empty.textContent = matches.length ? 'No videos from this source yet.' : 'Import a video or record a match to build your library.';
}

function render() {
  const matches = model.matches;
  const match = matches.find(entry => entry.id === selectedId);
  if (!match) libraryOpen = true;
  const { message, state } = model.capture;
  element('capture').textContent = /obs/i.test(message)
    ? (state === 'blocked' ? 'Recording blocked. Check your recording software.'
      : 'Recording unavailable. Check your capture setup.')
    : message;
  element('config').textContent = model.config_path;
  element('start').disabled = ['recording', 'blocked', 'setup'].includes(model.capture.state);
  element('stop').disabled = model.capture.state !== 'recording';
  element('library').hidden = !libraryOpen || activePage !== 'library';
  element('review-page').hidden = libraryOpen;
  element('library-toggle').setAttribute('aria-current', libraryOpen && activePage === 'library' ? 'page' : 'false');
  renderLibrary(matches);
  if (!match) {
    editor.clear();
    priorReview = null;
    if (video.hasAttribute('src')) {
      video.removeAttribute('src');
      video.load();
    }
    element('events').replaceChildren();
    return;
  }
  if (libraryOpen) return;
  if (reviewId !== match.id) {
    editor.clear();
    reviewId = match.id;
    element('previous').checked = false;
    element('events').replaceChildren();
    element('tower-candidates').replaceChildren();
    element('tower-review').open = false;
  }
  renderNotes(match);
  renderProgress(match);
  element('previous-choice').hidden = !match.previous;
  if (!match.previous) element('previous').checked = false;
  const previous = element('previous').checked;
  const timeline = previous ? match.previous : match;
  const { progress, notes, ...review } = match;
  const reviewKey = JSON.stringify([review, filter.value, previous, progress?.stage]);
  if (reviewKey === priorReview) return;
  priorReview = reviewKey;

  element('match-title').textContent = displayTitle(match);
  element('match-status').textContent = match.error || (match.state === 'ready'
    ? `Duration ${timestamp(match.duration_ms)}`
    : `Status · ${match.state}`);
  const idle = ['ready', 'error'].includes(match.state);
  if (match.state === 'queued') element('match-status').textContent = `Position in analysis queue · ${match.queue_position}`;
  if (match.state === 'processing') element('match-status').textContent = progress ? '' : 'Checking recording…';
  element('retry').hidden = !match.retryable;
  element('remove').hidden = !idle;
  video.hidden = !match.playable;
  const source = match.playable ? `/video/${match.id}` : null;
  if (source !== video.getAttribute('src')) {
    if (source) video.src = source;
    else { video.removeAttribute('src'); video.load(); }
  }

  const total = match.markers.length;
  const countLabel = `${total} event${total === 1 ? '' : 's'}`;
  element('timeline-status').textContent = match.incomplete
    ? (match.state === 'processing' && progress?.stage === 'analysis'
        ? `Processing · ${countLabel} detected so far`
        : `Partial timeline · ${countLabel} detected`)
    : '';
  const markers = timeline.markers.filter((marker) => filter.value === 'all' || categories[marker.type] === filter.value);
  editor.update(markers, match.duration_ms, match.playable);
  const candidates = timeline.tower_review || [];
  element('tower-review').hidden = !candidates.length || !['all', 'structure'].includes(filter.value);
  element('tower-summary').textContent = `Excluded tower predictions (${candidates.length})`;
  const reasons = {
    'low-score': `Below the ${percent(timeline.tower_threshold)} tower threshold`,
    duplicate: 'Same team, lane and tier as a stronger prediction',
    limit: 'Outside the 12 highest-ranked tower predictions'
  };
  updateRows(element('tower-candidates'), candidates, match.playable, reasons);
}

const noteBody = element('note-body');
const noteRole = element('note-role');
const noteStatus = element('note-status');
let noteMatch, editing, pinnedTime, noteKey, clockOffset;

function playheadMs() {
  return Math.round(video.currentTime * 1000);
}

function noteTime(ms) {
  if (clockOffset == null) return frameTime(ms);
  const game = ms + clockOffset;
  const seconds = Math.floor(Math.abs(game) / 1000);
  return (game < 0 ? '−' : '') + Math.floor(seconds / 60) + ':' + String(seconds % 60).padStart(2, '0');
}

async function syncClock(offset) {
  const id = noteMatch;
  try {
    await post('clock', {id, clock_offset_ms: offset});
    await refresh();
    if (noteMatch === id) element('clock-settings').open = false;
  } catch (error) {
    if (noteMatch === id) element('clock-status').textContent = error.message;
  }
}
element('clock-form').onsubmit = event => {
  event.preventDefault();
  if (!video.paused) {
    element('clock-status').textContent = 'Pause the video first.';
    return;
  }
  const value = element('clock-value').value;
  const [minutes, seconds] = value.replace(/^-/, '').split(':').map(Number);
  syncClock((value.startsWith('-') ? -1 : 1) * (minutes * 60 + seconds) * 1000 - playheadMs());
};
element('clock-reset').onclick = () => syncClock(null);

function updateNoteTime() {
  const prefix = clockOffset == null ? 'Video ' : 'Game ';
  element('note-time').textContent = prefix + noteTime(pinnedTime ?? playheadMs());
  element('note-pin').hidden = pinnedTime == null;
}
for (const event of ['timeupdate', 'pause', 'seeked']) video.addEventListener(event, updateNoteTime);

element('note-pin').onclick = () => {
  pinnedTime = null;
  updateNoteTime();
};
noteBody.oninput = () => {
  element('note-cancel').hidden = !editing && !noteBody.value;
  noteStatus.textContent = '';
};

function resetNote() {
  editing = pinnedTime = null;
  noteBody.value = noteStatus.textContent = '';
  noteRole.disabled = false;
  element('note-cancel').hidden = true;
  element('note-save').textContent = 'Save note';
  updateNoteTime();
}
element('note-cancel').onclick = resetNote;

async function changeNote(endpoint, data) {
  const form = element('note-form');
  form.inert = true;
  try {
    await post(endpoint, data);
    if (noteMatch !== data.id) return;
    if (endpoint === 'note' || editing === data.note_id) resetNote();
    noteStatus.textContent = endpoint === 'note' ? 'Saved' : 'Deleted';
    await refresh();
  } catch (error) {
    if (noteMatch === data.id) noteStatus.textContent = error.message;
  } finally {
    form.inert = false;
  }
}

element('note-form').onsubmit = event => {
  event.preventDefault();
  const body = noteBody.value.trim();
  if (!body) {
    noteStatus.textContent = 'Enter a note first.';
    return;
  }
  changeNote('note', {id: noteMatch, note_id: editing, role: noteRole.value,
    offset_ms: pinnedTime ?? playheadMs(), body});
};

function renderNotes(match) {
  element('notes').hidden = !match.playable || !(match.duration_ms > 0);
  if (noteMatch !== match.id) {
    noteMatch = match.id;
    element('clock-settings').open = false;
    element('clock-form').reset();
    element('clock-status').textContent = '';
    noteKey = null;
    resetNote();
  }
  const notes = match.notes || [];
  clockOffset = match.clock_offset_ms;
  updateNoteTime();
  const key = JSON.stringify([clockOffset, notes]);
  if (key === noteKey) return;
  noteKey = key;
  for (const role of ['player', 'coach']) element(role + '-notes').replaceChildren();
  for (const note of notes) {
    const row = document.createElement('li');
    function button(label, action) {
      const control = document.createElement('button');
      control.textContent = label;
      control.onclick = action;
      row.append(control);
    }
    button(noteTime(note.offset_ms), () => {
      editor.seek(note.offset_ms);
      video.scrollIntoView({block: 'nearest'});
    });
    button('Edit', () => {
      if (noteBody.value && editing !== note.note_id && !confirm('Discard your draft?')) return;
      editing = note.note_id;
      pinnedTime = note.offset_ms;
      noteRole.value = note.role;
      noteRole.disabled = true;
      noteBody.value = note.body;
      noteStatus.textContent = '';
      element('note-save').textContent = 'Save changes';
      element('note-cancel').hidden = false;
      updateNoteTime();
      noteBody.focus();
    });
    button('Delete', () => {
      if (confirm('Delete this note?')) changeNote('delete-note', {id: match.id, note_id: note.note_id});
    });
    const text = document.createElement('p');
    text.textContent = note.body;
    row.append(text);
    element(note.role + '-notes').append(row);
  }
}

async function refresh() {
  const response = await fetch('/api/state');
  if (!response.ok) throw new Error('The Argus service is unavailable.');
  model = await response.json();
  if (!importing) setImportDisabled(false);
  render();
}

async function post(name, body) {
  const file = body instanceof File;
  const headers = { 'X-Argus-Token': model.token, 'Content-Type': file ? 'video/mp4' : 'application/json' };
  if (file) headers['X-Argus-File-Name'] = encodeURIComponent(body.name);
  const response = await fetch(`/api/${name}`, {
    method: 'POST',
    headers,
    body: file ? body : JSON.stringify(body)
  });
  const data = await response.json();
  if (!response.ok) throw new Error(data.error);
  return data;
}

let importing = false;
function setImportDisabled(disabled) {
  for (const id of ['import-file', 'import']) {
    element(id).querySelector('button').disabled = disabled;
  }
}

async function importRecording(form, endpoint, body, pendingMessage) {
  const status = element('import-status');
  importing = true;
  setImportDisabled(true);
  status.textContent = pendingMessage;
  try {
    const result = await post(endpoint, body);
    form.reset();
    selectedId = result.id;
    libraryOrigin = 'all';
    syncLibraryFilters();
    status.textContent = 'Match queued for analysis.';
    await refresh();
  } catch (error) {
    status.textContent = error.message;
  } finally {
    importing = false;
    setImportDisabled(false);
  }
}

async function action(name, body) {
  element('notice').textContent = '';
  try {
    const data = await post(name, body);
    if (data.id) selectedId = data.id;
    await refresh();
    return true;
  } catch (error) {
    element('notice').textContent = error.message;
    return false;
  }
}

const editor = createTimeline({ element, video, timestamp, frameTime, eventLabel, percent, updateRows });
element('sections').onclick = event => {
  const button = event.target.closest('button');
  if (!button) return;
  video.pause();
  libraryOpen = true;
  activePage = button.getAttribute('aria-controls');
  element('review-page').hidden = true;
  for (const item of element('sections').querySelectorAll('button')) {
    item.setAttribute('aria-current', item === button ? 'page' : 'false');
    element(item.getAttribute('aria-controls')).hidden = item !== button;
  }
  element(activePage + '-title').focus();
};
function syncLibraryFilters() {
  for (const button of element('library-filters').querySelectorAll('button')) {
    button.setAttribute('aria-pressed', String(button.dataset.origin === libraryOrigin));
  }
}
element('library-filters').onclick = event => {
  const button = event.target.closest('button[data-origin]');
  if (!button || !model) return;
  libraryOrigin = button.dataset.origin;
  syncLibraryFilters();
  renderLibrary(model.matches);
};
element('previous').onchange = filter.onchange = () => { if (model) render(); };
element('start').onclick = () => action('start', {});
element('stop').onclick = () => action('stop', {});
element('retry').onclick = () => action('retry', { id: selectedId });
element('remove').onclick = () => {
  const match = model.matches.find((entry) => entry.id === selectedId);
  if (!match) return;
  const date = new Date(match.created).toLocaleString();
  if (window.confirm(`Remove the match from ${date} and its timeline and notes from the library? Video files will stay on disk.`)) {
    action('remove', { id: match.id });
  }
};
element('import-file').onsubmit = event => {
  event.preventDefault();
  if (importing || !model) return;
  const file = element('recording-file').files[0];
  if (!file?.size || !/\.mp4$/i.test(file.name)) {
    element('import-status').textContent = 'Choose a nonempty MP4 file.';
    return;
  }
  return importRecording(event.currentTarget, 'import-file', file, 'Copying the recording to the local library…');
};
element('import').onsubmit = event => {
  event.preventDefault();
  if (importing || !model) return;
  return importRecording(event.currentTarget, 'import', { path: element('path').value.trim() }, 'Checking the recording…');
};

async function poll() {
  try { await refresh(); }
  catch (error) { element('capture').textContent = error.message; }
  setTimeout(poll, 1500);
}

poll();
