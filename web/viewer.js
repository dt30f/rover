'use strict';

const statusLabel = document.querySelector('#status');
const monitor = document.querySelector('#monitor');
const video = document.querySelector('#video');
const context = video.getContext('2d');
const resolution = document.querySelector('#resolution');
const empty = document.querySelector('#empty');
const heading = document.querySelector('#message');
const hint = document.querySelector('#hint');
const form = document.querySelector('#access-form');
const keyInput = document.querySelector('#access-key');
const logout = document.querySelector('#logout');
const rotate = document.querySelector('#rotate');
const expand = document.querySelector('#expand');

let key = sessionStorage.getItem('rover-view-key') || '';
let socket = null;
let retry = 0;
let watchdog = 0;
let picture = null;
let rotation = Number(localStorage.getItem('rover-camera-rotation')) || 0;

function show(state, label, title, detail) {
  if (state === 'live' && document.documentElement.dataset.state === 'live') return;
  document.documentElement.dataset.state = state;
  statusLabel.textContent = label;
  const live = state === 'live';
  video.hidden = !live;
  empty.hidden = live;
  resolution.hidden = !live;
  rotate.disabled = !live;
  expand.disabled = !live && !isExpanded();
  form.hidden = Boolean(key);
  logout.hidden = !key;
  if (!live) {
    picture = null;
    heading.textContent = title;
    hint.textContent = detail;
  }
}

function lock(message) {
  key = '';
  sessionStorage.removeItem('rover-view-key');
  clearTimeout(retry);
  clearTimeout(watchdog);
  const previous = socket;
  socket = null;
  previous?.close();
  show(message ? 'error' : 'locked', message ? 'Pristup odbijen' : 'Pristup zaključan',
    'Otvori prenos', message || 'Unesi ključ za gledanje koji je podešen na serveru.');
}

function drawPicture() {
  if (!picture) return;
  const width = picture.naturalWidth;
  const height = picture.naturalHeight;
  const sideways = rotation % 180 !== 0;
  const displayWidth = sideways ? height : width;
  const displayHeight = sideways ? width : height;
  if (video.width !== displayWidth || video.height !== displayHeight) {
    video.width = displayWidth;
    video.height = displayHeight;
    resolution.textContent = `${displayWidth} × ${displayHeight}`;
  }
  context.setTransform(1, 0, 0, 1, displayWidth / 2, displayHeight / 2);
  context.rotate(rotation * Math.PI / 180);
  context.drawImage(picture, -width / 2, -height / 2);
}

function expectReply(connection, message) {
  if (socket !== connection || connection.readyState !== WebSocket.OPEN) return;
  connection.send(message);
  clearTimeout(watchdog);
  watchdog = setTimeout(() => connection.close(), 9500);
}

async function displayFrame(data, connection) {
  const image = new Image();
  const url = URL.createObjectURL(new Blob([data], { type: 'image/jpeg' }));
  try {
    const loaded = new Promise((resolve, reject) => {
      image.onload = resolve;
      image.onerror = reject;
    });
    image.src = url;
    await loaded;
    if (socket !== connection || connection.readyState !== WebSocket.OPEN) return;
    picture = image;
    drawPicture();
    show('live', 'Uživo');
  } catch {
    if (socket === connection) show('waiting', 'Čeka se kadar', 'Čeka se slika', 'Sledeći ispravan kadar će se prikazati automatski.');
  } finally {
    URL.revokeObjectURL(url);
    expectReply(connection, 'next');
  }
}

function connect() {
  if (!key) return;
  clearTimeout(retry);
  clearTimeout(watchdog);
  show('connecting', 'Povezivanje', 'Povezivanje sa serverom', 'Prikaz će se otvoriti čim prenos bude dostupan.');
  const url = new URL('/api/watch', location.href);
  url.protocol = location.protocol === 'https:' ? 'wss:' : 'ws:';
  const connection = new WebSocket(url);
  socket = connection;
  connection.binaryType = 'arraybuffer';
  watchdog = setTimeout(() => connection.close(), 9500);
  connection.addEventListener('open', () => expectReply(connection, key));
  connection.addEventListener('message', (event) => {
    if (socket !== connection) return;
    clearTimeout(watchdog);
    if (event.data === 'ready' || event.data === 'waiting') {
      show('waiting', 'Kamera van mreže', 'Čeka se kamera', 'Pokreni prenos u Android aplikaciji Rover kamera.');
      expectReply(connection, 'next');
    } else if (event.data instanceof ArrayBuffer) {
      void displayFrame(event.data, connection);
    }
  });
  connection.addEventListener('close', (event) => {
    if (socket !== connection) return;
    clearTimeout(watchdog);
    if (event.code === 1008 && event.reason === 'invalid key') {
      lock('Proveri ključ za gledanje i pokušaj ponovo.');
      keyInput.focus();
      return;
    }
    socket = null;
    show('connecting', 'Veza prekinuta', 'Ponovno povezivanje', 'Prikaz će se vratiti kada server bude dostupan.');
    retry = setTimeout(connect, 1500);
  });
}

form.addEventListener('submit', (event) => {
  event.preventDefault();
  key = keyInput.value.trim();
  if (!key) return;
  sessionStorage.setItem('rover-view-key', key);
  keyInput.value = '';
  connect();
});
logout.addEventListener('click', () => {
  setExpanded(false);
  lock();
  keyInput.focus();
});
rotate.addEventListener('click', () => {
  rotation = (rotation + 90) % 360;
  localStorage.setItem('rover-camera-rotation', String(rotation));
  drawPicture();
});

function isExpanded() {
  return document.fullscreenElement === monitor || monitor.classList.contains('expanded');
}

function updateExpandButton() {
  const expanded = isExpanded();
  expand.setAttribute('aria-pressed', String(expanded));
  expand.textContent = expanded ? 'Izađi iz celog ekrana' : 'Ceo ekran';
  expand.disabled = !expanded && !picture;
}

async function setExpanded(enabled) {
  if (enabled) {
    try {
      await monitor.requestFullscreen();
    } catch {
      monitor.classList.add('expanded');
    }
  } else {
    monitor.classList.remove('expanded');
    if (document.fullscreenElement === monitor) await document.exitFullscreen();
  }
  updateExpandButton();
}

expand.addEventListener('click', () => void setExpanded(!isExpanded()));
document.addEventListener('fullscreenchange', updateExpandButton);
document.addEventListener('keydown', (event) => {
  if (event.key === 'Escape' && monitor.classList.contains('expanded')) void setExpanded(false);
});

if (key) connect();
