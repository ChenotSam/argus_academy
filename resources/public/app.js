'use strict';

const element = (id) => document.getElementById(id);
const video = element('video');
const filter = element('filter');
const labels = {
  kill: 'Kill', death: 'Death', assist: 'Assist', tower: 'Tower destroyed',
  phoenix: 'Phoenix destroyed', 'gold-fury': 'Gold Fury secured',
  'fire-giant': 'Fire Giant secured', pyromancer: 'Pyromancer secured'
};
const categories = {
  kill: 'combat', death: 'combat', assist: 'combat', tower: 'structure',
  phoenix: 'structure', 'gold-fury': 'objective', 'fire-giant': 'objective', pyromancer: 'objective'
};

let selectedId;
let model;
let priorLibrary;
let priorReview;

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
  const details = [marker.team, marker.lane && `${marker.lane} lane`, marker.tier && `tier ${marker.tier}`].filter(Boolean);
  return details.length ? `${label} · ${details.join(', ')}` : label;
}

function render() {
  const matches = model.matches;
  if (!matches.some((match) => match.id === selectedId)) selectedId = matches[0]?.id;
  element('capture').textContent = model.capture.message;
  element('config').textContent = model.config_path;
  element('start').disabled = ['recording', 'blocked', 'setup'].includes(model.capture.state);
  element('stop').disabled = model.capture.state !== 'recording';
  const libraryKey = JSON.stringify([selectedId, matches.map(({ id, state }) => [id, state])]);
  if (priorLibrary !== libraryKey) {
    priorLibrary = libraryKey;
    element('matches').replaceChildren(...matches.map((match) => {
      const item = document.createElement('li');
      const button = document.createElement('button');
      button.textContent = `${new Date(match.created).toLocaleString()} · ${match.state}`;
      button.setAttribute('aria-current', String(match.id === selectedId));
      button.onclick = () => { selectedId = match.id; render(); };
      item.append(button);
      return item;
    }));
  }

  const match = matches.find((entry) => entry.id === selectedId);
  element('empty').hidden = Boolean(match);
  element('review').hidden = !match;
  if (!match) return;
  const reviewKey = JSON.stringify([match, filter.value]);
  if (reviewKey === priorReview) return;
  priorReview = reviewKey;

  element('match-title').textContent = match.partial ? 'Partial match recording' : 'Match review';
  element('match-status').textContent = match.error || (match.state === 'ready'
    ? `Duration ${timestamp(match.duration_ms)}`
    : `Status · ${match.state}`);
  element('retry').hidden = !match.retryable || !['ready', 'error'].includes(match.state);
  video.hidden = !match.playable;
  const source = match.playable ? `/video/${match.id}` : null;
  if (source !== video.getAttribute('src')) {
    if (source) video.src = source;
    else { video.removeAttribute('src'); video.load(); }
  }

  const markers = match.markers.filter((marker) => filter.value === 'all' || categories[marker.type] === filter.value);
  element('count').textContent = `(${markers.length})`;
  element('events').replaceChildren(...markers.map((marker) => {
    const item = document.createElement('li');
    const button = document.createElement('button');
    const time = document.createElement('time');
    time.textContent = timestamp(marker.offset_ms);
    button.disabled = !match.playable;
    button.append(time, eventLabel(marker));
    button.onclick = () => { video.currentTime = marker.offset_ms / 1000; };
    item.append(button);
    return item;
  }));
}

async function refresh() {
  const response = await fetch('/api/state');
  if (!response.ok) throw new Error('The Argus service is unavailable.');
  model = await response.json();
  render();
}

async function action(name, body) {
  element('notice').textContent = '';
  try {
    const response = await fetch(`/api/${name}`, {
      method: 'POST',
      headers: { 'X-Argus-Token': model.token, 'Content-Type': 'application/json' },
      body: JSON.stringify(body)
    });
    const data = await response.json();
    if (!response.ok) throw new Error(data.error);
    if (data.id) selectedId = data.id;
    await refresh();
    return true;
  } catch (error) {
    element('notice').textContent = error.message;
    return false;
  }
}

filter.onchange = () => { if (model) render(); };
element('start').onclick = () => action('start', {});
element('stop').onclick = () => action('stop', {});
element('retry').onclick = () => action('retry', { id: selectedId });
element('import').onsubmit = async (event) => {
  event.preventDefault();
  if (await action('import', { path: element('path').value.trim() })) event.target.reset();
};

async function poll() {
  try { await refresh(); }
  catch (error) { element('capture').textContent = error.message; }
  setTimeout(poll, 1500);
}

poll();
