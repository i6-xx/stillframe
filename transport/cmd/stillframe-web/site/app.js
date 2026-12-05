'use strict';

const byId = (id) => document.getElementById(id);
const viewNames = { send: 'Send photos', gallery: 'Frame gallery', frames: 'Paired frames' };
const maxPhotos = 30;
const pageSize = 20;
const state = {
  view: '', frames: [], frame: '', photos: [], selecting: false, sending: false,
  pairing: false, gallery: null, galleryBusy: false, shown: 0, previews: new Map(),
  galleryRequest: null, openedPhoto: null, photoBusy: false,
};

function element(tag, className, text) {
  const node = document.createElement(tag);
  if (className) node.className = className;
  if (text) node.textContent = text;
  return node;
}

function icon(name) {
  const svg = document.createElementNS('http://www.w3.org/2000/svg', 'svg');
  const use = document.createElementNS('http://www.w3.org/2000/svg', 'use');
  svg.setAttribute('aria-hidden', 'true');
  use.setAttribute('href', `#i-${name}`);
  svg.append(use);
  return svg;
}

function button(label, action, style = 'secondary', symbol) {
  const node = element('button', `button ${style}`);
  node.type = 'button';
  if (symbol) node.append(icon(symbol));
  node.append(label);
  node.addEventListener('click', action);
  return node;
}

function status(id, text = '', error = false) {
  const node = byId(id);
  node.textContent = text;
  node.classList.toggle('error', error);
  node.hidden = !text;
}

async function api(path, { method = 'GET', body, binary = false, signal } = {}) {
  const headers = { 'X-Stillframe': 'web' };
  if (body && !(body instanceof FormData)) {
    headers['Content-Type'] = 'application/json';
    body = JSON.stringify(body);
  }
  let response;
  try {
    response = await fetch(`/api/${path}`, { method, headers, body, signal, cache: 'no-store' });
  } catch (error) {
    if (error.name === 'AbortError') throw error;
    throw new Error('The Stillframe server could not be reached. Check that it is running and try again.');
  }
  if (binary && response.ok) {
    return { blob: await response.blob(), disposition: response.headers.get('Content-Disposition') };
  }
  const data = await response.json().catch(() => undefined);
  if (!response.ok || data === undefined) {
    throw new Error(data?.error || 'The Stillframe server could not complete the request.');
  }
  return data;
}

function frameQuery(frame = state.frame, extra = {}) {
  return new URLSearchParams({ frame, ...extra }).toString();
}

function saved(key, value) {
  try {
    if (value === undefined) return localStorage.getItem(key) || '';
    localStorage.setItem(key, value);
  } catch {
    // The app still works if this browser disables local storage.
    return '';
  }
}

function emptyView(container, symbol, title, copy, action) {
  const marker = element('span', 'state-icon');
  marker.append(icon(symbol));
  container.replaceChildren(marker, element('h2', '', title), element('p', '', copy));
  if (action) container.append(action);
}

function updateFrames() {
  for (const id of ['send-frame', 'gallery-frame']) {
    const select = byId(id);
    select.replaceChildren(...state.frames.map((name) => new Option(name, name)));
    if (!state.frames.length) select.add(new Option('No paired frames', ''));
    select.value = state.frame;
    select.disabled = !state.frame || state.sending || state.galleryBusy;
  }
  const paired = Boolean(state.frame);
  byId('destination-copy').hidden = paired;
  byId('destination-pair').hidden = paired;
  byId('destination-select').hidden = !paired;
  byId('gallery-controls').hidden = !paired;
  byId('refresh-gallery').disabled = !paired || state.galleryBusy || state.sending;

  const list = byId('frames-list');
  list.classList.toggle('empty-view', !state.frames.length);
  if (!state.frames.length) {
    emptyView(list, 'frame', 'No paired frames', 'Add a Frameo frame using the friend code shown on the device.',
      button('Pair a frame', openPair, 'primary', 'plus'));
    return;
  }
  list.replaceChildren(...state.frames.map((frame) => {
    const row = element('div', 'frame-row');
    const marker = element('span', 'state-icon');
    marker.append(icon('frame'));
    const selected = frame === state.frame;
    const choose = selected ? element('span', 'frame-state') : button('Select frame', () => {
      setFrame(frame);
      list.querySelector('.frame-state')?.focus();
    });
    if (selected) {
      choose.append(icon('check'), 'Selected');
      choose.tabIndex = -1;
    } else {
      choose.disabled = state.sending;
      choose.setAttribute('aria-label', `Select ${frame}`);
    }
    const forget = button('Forget', () => forgetFrame(frame), 'destructive-outline');
    forget.disabled = state.sending;
    forget.setAttribute('aria-label', `Forget ${frame}`);
    row.append(marker, element('h2', '', frame), choose, forget);
    return row;
  }));
}

function setFrame(frame) {
  if (frame === state.frame) return;
  state.frame = frame;
  saved('stillframe-frame', frame);
  updateFrames();
  updateSendControls();
  if (state.view === 'gallery') loadGallery();
}

async function refreshFrames(preferred = state.frame) {
  state.frames = await api('frames');
  setFrame(state.frames.includes(preferred) ? preferred : (state.frames[0] || ''));
  updateFrames();
  updateSendControls();
}

function openPair() {
  if (state.sending || state.pairing) return;
  status('pair-status');
  const form = byId('pair-form');
  form.elements.sender.value ||= saved('stillframe-sender');
  byId('pair-dialog').showModal();
}

byId('pair-form').addEventListener('submit', async (event) => {
  event.preventDefault();
  const form = event.currentTarget;
  const code = form.elements.code.value.replace(/[\s-]/g, '');
  const name = form.elements.name.value.trim();
  const sender = form.elements.sender.value.trim();
  if (!/^[0-9]{7,31}$/.test(code) || !name || !sender) {
    status('pair-status', 'Enter the digits shown on the frame and fill in both names.', true);
    return;
  }
  state.pairing = true;
  for (const control of form.elements) control.disabled = true;
  status('pair-status', 'Connecting to your frame…');
  try {
    await api('frames', { method: 'POST', body: { code, name, sender } });
    saved('stillframe-sender', sender);
    await refreshFrames(name);
    byId('pair-dialog').close();
    form.reset();
    status('send-status', `${name} is paired.`);
  } catch (error) {
    status('pair-status', error.message, true);
  } finally {
    state.pairing = false;
    for (const control of form.elements) control.disabled = false;
  }
});

function confirmAction(title, message, label) {
  const dialog = byId('confirm-dialog');
  byId('confirm-title').textContent = title;
  byId('confirm-message').textContent = message;
  byId('confirm-action').textContent = label;
  dialog.returnValue = 'cancel';
  dialog.showModal();
  return new Promise((resolve) => {
    dialog.addEventListener('close', () => resolve(dialog.returnValue === 'confirm'), { once: true });
  });
}

async function forgetFrame(frame) {
  if (!await confirmAction('Forget this frame?', `You’ll need a new friend code to pair ${frame} again.`, 'Forget frame')) return;
  try {
    await api(`frames?${frameQuery(frame)}`, { method: 'DELETE' });
    await refreshFrames();
  } catch (error) {
    const notice = element('p', 'notice error', error.message);
    notice.setAttribute('role', 'status');
    byId('frames-list').prepend(notice);
  }
}

function updateSendControls() {
  const count = state.photos.length;
  const busy = state.sending || state.selecting;
  const quantity = `${count} ${count === 1 ? 'photo' : 'photos'}`;
  byId('photo-count').textContent = `${count} of ${maxPhotos}`;
  byId('send-summary').textContent = count ? `${quantity}${state.frame ? ` to ${state.frame}` : ' selected'}` : 'No photos selected';
  byId('empty-upload').hidden = count !== 0;
  byId('selected-upload').hidden = count === 0;
  byId('choose-files').disabled = busy;
  byId('add-files').disabled = busy || count >= maxPhotos;
  byId('caption').disabled = state.sending;
  byId('fit').disabled = state.sending;
  byId('send-frame').disabled = !state.frame || state.sending;
  byId('send-photos').disabled = busy || !count;
  const send = byId('send-photos');
  send.querySelector('span').textContent = state.sending
    ? 'Sending…' : !count ? 'Send photos' : !state.frame ? 'Pair a frame' : count === 1 ? 'Send photo' : `Send ${count} photos`;
  send.querySelector('use').setAttribute('href', count && !state.frame ? '#i-link' : '#i-send');
  document.querySelectorAll('[data-pair]').forEach((control) => { control.disabled = state.sending; });
  byId('selected-photos').querySelectorAll('.remove-photo').forEach((control) => { control.disabled = busy; });
}

function renderPhotos() {
  const grid = byId('selected-photos');
  grid.replaceChildren(...state.photos.map((entry, index) => {
    const tile = element('div', 'selected-tile');
    const preview = thumbnail(`Preview ${entry.file.name}`, () => showPhoto(entry));
    preview.append(photoImage(entry.url));
    const remove = element('button', 'icon-button remove-photo');
    remove.setAttribute('aria-label', `Remove ${entry.file.name}`);
    remove.type = 'button';
    remove.append(icon('close'));
    remove.addEventListener('click', () => {
      removePhoto(entry);
      renderPhotos();
      status('send-status');
      (grid.children[index] || grid.lastElementChild)?.querySelector('.remove-photo').focus();
      if (!grid.children.length) byId('choose-files').focus();
    });
    tile.append(preview, remove);
    return tile;
  }));
  updateFramePreview();
  updateSendControls();
}

function removePhoto(entry) {
  state.photos = state.photos.filter((item) => item !== entry);
  URL.revokeObjectURL(entry.url);
}

function updateFramePreview() {
  const first = state.photos[0];
  const image = byId('frame-preview-image');
  const source = first?.url || 'alpine-lake.jpg';
  if (image.getAttribute('src') !== source) image.src = source;
  image.alt = first ? `Preview of ${first.file.name}` : 'Alpine lake in an example photo frame';
  byId('frame-preview-mat').classList.toggle('fit-preview', Boolean(first) && byId('fit').checked);
  byId('frame-preview-label').textContent = first ? 'First photo in a sample frame' : 'Example frame preview';
}

function updateCaptionCount() {
  const caption = byId('caption');
  byId('caption-count').textContent = `${caption.value.length} / ${caption.maxLength}`;
}

async function addFiles(files) {
  if (state.selecting || state.sending || !files.length) return;
  state.selecting = true;
  updateSendControls();
  status('send-status', 'Opening photos…');
  let skipped = 0;
  let limited = false;
  for (const file of files) {
    if (state.photos.length === maxPhotos) {
      limited = true;
      break;
    }
    if (file.type && !file.type.startsWith('image/')) {
      skipped++;
      continue;
    }
    const url = URL.createObjectURL(file);
    const image = photoImage(url);
    try {
      await image.decode();
      state.photos.push({ file, url });
    } catch {
      URL.revokeObjectURL(url);
      skipped++;
    }
  }
  state.selecting = false;
  renderPhotos();
  const notes = [];
  if (skipped) notes.push(`${skipped === 1 ? 'One file' : `${skipped} files`} could not be opened as ${skipped === 1 ? 'a photo' : 'photos'}.`);
  if (limited) notes.push(`You can send up to ${maxPhotos} photos at a time.`);
  if (notes.length) status('send-status', notes.join(' '), Boolean(skipped));
  else status('send-status');
}

async function prepareJPEG(entry) {
  const image = photoImage(entry.url);
  await image.decode();
  const ratio = Math.min(1, 2560 / Math.max(image.naturalWidth, image.naturalHeight));
  const canvas = document.createElement('canvas');
  canvas.width = Math.max(1, Math.round(image.naturalWidth * ratio));
  canvas.height = Math.max(1, Math.round(image.naturalHeight * ratio));
  const context = canvas.getContext('2d', { alpha: false });
  if (!context) throw new Error('Your browser could not prepare this photo.');
  context.fillStyle = '#fff';
  context.fillRect(0, 0, canvas.width, canvas.height);
  context.drawImage(image, 0, 0, canvas.width, canvas.height);
  return new Promise((resolve, reject) => {
    canvas.toBlob((blob) => {
      if (blob) resolve(blob);
      else reject(new Error('Your browser could not convert this photo to JPEG.'));
    }, 'image/jpeg', 0.9);
  });
}

async function sendPhotos() {
  if (state.sending || !state.photos.length) return;
  if (!state.frame) {
    openPair();
    return;
  }
  const frame = state.frame;
  const batch = [...state.photos];
  const caption = byId('caption').value.trim();
  const fit = String(byId('fit').checked);
  state.sending = true;
  updateSendControls();
  updateFrames();
  let sent = 0;
  try {
    for (const entry of batch) {
      status('send-status', `Sending photo ${sent + 1} of ${batch.length} to ${frame}…`);
      const jpeg = await prepareJPEG(entry);
      const body = new FormData();
      body.append('frame', frame);
      body.append('caption', caption);
      body.append('fit', fit);
      body.append('photo', jpeg, 'photo.jpg');
      await api('send', { method: 'POST', body });
      sent++;
      if (state.openedPhoto === entry) byId('photo-dialog').close();
      removePhoto(entry);
      renderPhotos();
    }
    byId('caption').value = '';
    updateCaptionCount();
    status('send-status', `${sent} ${sent === 1 ? 'photo' : 'photos'} sent to ${frame}.`);
  } catch (error) {
    status('send-status', `${sent ? `${sent} of ${batch.length} confirmed. ` : ''}${error.message}`, true);
  } finally {
    state.sending = false;
    updateSendControls();
    updateFrames();
    if (state.view === 'gallery') loadGallery();
  }
}

function thumbnail(label, action) {
  const node = element('button', 'thumbnail');
  node.setAttribute('aria-label', label);
  node.type = 'button';
  node.append(icon('image'));
  node.addEventListener('click', action);
  return node;
}

function photoImage(url) {
  const image = element('img');
  image.alt = '';
  image.decoding = 'async';
  if (url) image.src = url;
  return image;
}

function clearGallery() {
  state.galleryRequest?.abort();
  state.galleryRequest = null;
  state.galleryBusy = false;
  if (state.openedPhoto?.id && byId('photo-dialog').open) byId('photo-dialog').close();
  for (const preview of state.previews.values()) {
    if (preview.url) URL.revokeObjectURL(preview.url);
  }
  state.previews.clear();
  previewObserver.disconnect();
  byId('gallery-photos').replaceChildren();
  state.gallery = null;
  state.shown = 0;
}

async function loadGallery() {
  clearGallery();
  status('gallery-status');
  const area = byId('gallery-empty');
  area.hidden = false;
  byId('gallery-photos').hidden = true;
  byId('load-more').hidden = true;
  if (!state.frame || state.sending) {
    if (state.sending) emptyView(area, 'send', 'Photos are sending', 'The gallery will load when the batch finishes.');
    else emptyView(area, 'frame', 'Pair a frame to see its photos', 'Photos appear here after you pair a frame and its owner approves photo access.',
      button('Pair a frame', openPair, 'primary', 'plus'));
    updateFrames();
    return;
  }
  const controller = new AbortController();
  state.galleryRequest = controller;
  state.galleryBusy = true;
  updateFrames();
  emptyView(area, 'image', 'Loading gallery…', `Checking photo access on ${state.frame}.`);
  try {
    const gallery = await api(`gallery?${frameQuery()}`, { signal: controller.signal });
    if (!controller.signal.aborted) {
      state.gallery = gallery;
      renderGallery();
    }
  } catch (error) {
    if (!controller.signal.aborted) emptyView(area, 'image', 'Gallery unavailable', error.message,
      button('Try again', loadGallery, 'secondary', 'refresh'));
  } finally {
    if (!controller.signal.aborted) {
      state.galleryBusy = false;
      updateFrames();
    }
  }
}

function renderGallery() {
  const gallery = state.gallery;
  const area = byId('gallery-empty');
  if (!gallery.canView) {
    emptyView(area, 'lock', 'Photo access is required', 'Ask the frame owner to approve photo access on the frame.',
      button('Request photo access', () => requestAccess(false), 'primary', 'lock'));
    return;
  }
  if (!gallery.canManage) {
    const message = byId('gallery-status');
    status('gallery-status', 'You can view and download photos. ');
    message.append(button('Request management access', () => requestAccess(true), 'secondary'));
  }
  if (!gallery.photos.length) {
    emptyView(area, 'image', 'No photos on this frame', 'Send photos to this frame to see them here.',
      button('Send photos', () => { location.hash = '#send'; }, 'primary', 'send'));
    return;
  }
  area.hidden = true;
  byId('gallery-photos').hidden = false;
  addGalleryPage();
}

async function requestAccess(manage) {
  if (state.galleryBusy) return;
  const controller = state.galleryRequest;
  state.galleryBusy = true;
  updateFrames();
  status('gallery-status', 'Waiting for the owner to approve the request on the frame…');
  byId('gallery-empty').querySelectorAll('button').forEach((control) => { control.disabled = true; });
  try {
    await api(`gallery/access?${frameQuery()}`, { method: 'POST', body: { manage }, signal: controller.signal });
    if (!controller.signal.aborted) await loadGallery();
  } catch (error) {
    if (controller.signal.aborted) return;
    state.galleryBusy = false;
    updateFrames();
    status('gallery-status', error.message, true);
    byId('gallery-status').append(' ', button('Try again', () => requestAccess(manage), 'secondary'));
    byId('gallery-empty').querySelectorAll('button').forEach((control) => { control.disabled = false; });
  }
}

function photoLabel(photo) {
  return photo.date > 0 ? `Photo from ${new Date(photo.date).toLocaleDateString()}` : 'Frame photo';
}

function previewURL(id) {
  if (state.previews.has(id)) return state.previews.get(id).pending;
  const { signal } = state.galleryRequest;
  const preview = {};
  preview.pending = api(`gallery/photo?${frameQuery(state.frame, { id, preview: true })}`, { binary: true, signal })
    .then(({ blob }) => {
      if (signal.aborted) throw new DOMException('Gallery closed', 'AbortError');
      preview.url = URL.createObjectURL(blob);
      return preview.url;
    }).catch((error) => {
      if (state.previews.get(id) === preview) state.previews.delete(id);
      throw error;
    });
  state.previews.set(id, preview);
  return preview.pending;
}

const previewObserver = new IntersectionObserver((entries) => {
  for (const { target, isIntersecting } of entries) {
    if (!isIntersecting || !state.galleryRequest || !target.isConnected) continue;
    previewObserver.unobserve(target);
    previewURL(target.dataset.photo).then(async (url) => {
      const image = photoImage(url);
      await image.decode();
      if (target.isConnected) target.replaceChildren(image);
    }).catch(() => {});
  }
}, { rootMargin: '100px' });

function addGalleryPage() {
  const area = byId('gallery-photos');
  const photos = state.gallery.photos;
  const next = photos.slice(state.shown, state.shown + pageSize);
  for (const photo of next) {
    const label = photoLabel(photo);
    const node = thumbnail(photo.visible ? label : `${label}, hidden on frame`, () => showPhoto(photo));
    node.dataset.photo = photo.id;
    const tile = element('div', 'gallery-tile');
    const meta = element('div', 'gallery-meta');
    meta.setAttribute('aria-hidden', 'true');
    meta.append(element('span', '', photo.date > 0 ? new Date(photo.date).toLocaleDateString() : 'Frame photo'));
    if (!photo.visible) meta.append(element('span', '', 'Hidden on frame'));
    tile.append(node, meta);
    area.append(tile);
    previewObserver.observe(node);
  }
  state.shown += next.length;
  byId('load-more').hidden = state.shown >= photos.length;
}

async function showPhoto(photo) {
  const dialog = byId('photo-dialog');
  const image = byId('photo-preview');
  state.openedPhoto = photo;
  byId('photo-title').textContent = photo.id ? photoLabel(photo) : 'Photo preview';
  byId('photo-actions').hidden = !photo.id;
  byId('display-photo').hidden = !photo.visible || !state.gallery?.canManage;
  byId('delete-photo').hidden = !state.gallery?.canManage;
  image.removeAttribute('src');
  image.alt = photo.id ? 'Photo stored on your frame' : photo.file.name;
  status('photo-status', photo.id ? 'Opening preview…' : '');
  dialog.showModal();
  try {
    const url = photo.id ? await previewURL(photo.id) : photo.url;
    if (state.openedPhoto !== photo || !dialog.open) return;
    image.src = url;
    await image.decode();
    if (state.openedPhoto === photo) status('photo-status');
  } catch (error) {
    if (state.openedPhoto !== photo) return;
    image.removeAttribute('src');
    status('photo-status', 'This preview could not be opened. You can still try downloading the original.', true);
  }
}

async function photoAction(action) {
  const photo = state.openedPhoto;
  if (!photo?.id || state.photoBusy) return;
  const frame = state.frame;
  if (action === 'delete' && !await confirmAction('Delete this photo?', 'This permanently removes the photo from the frame.', 'Delete photo')) return;
  if (state.openedPhoto !== photo || state.frame !== frame) return;
  state.photoBusy = true;
  const controls = byId('photo-dialog').querySelectorAll('button');
  controls.forEach((control) => { control.disabled = true; });
  const query = frameQuery(frame, { id: photo.id });
  try {
    if (action === 'download') {
      status('photo-status', 'Downloading original…');
      const { blob, disposition } = await api(`gallery/photo?${query}`, { binary: true });
      const url = URL.createObjectURL(blob);
      const link = element('a');
      link.href = url;
      link.download = /filename="?([^";]+)"?/i.exec(disposition || '')?.[1] || `stillframe-${photo.id}`;
      link.click();
      setTimeout(() => URL.revokeObjectURL(url), 30_000);
      status('photo-status', 'Download ready.');
    } else if (action === 'display') {
      status('photo-status', 'Sending display request…');
      await api(`gallery/display?${query}`, { method: 'POST' });
      status('photo-status', 'Display request sent.');
    } else {
      status('photo-status', 'Deleting photo…');
      await api(`gallery/photo?${query}`, { method: 'DELETE' });
      byId('photo-dialog').close();
      if (state.view === 'gallery' && state.frame === frame) await loadGallery();
    }
  } catch (error) {
    status('photo-status', error.message, true);
  } finally {
    state.photoBusy = false;
    controls.forEach((control) => { control.disabled = false; });
  }
}

function navigate() {
  const requested = location.hash.slice(1);
  const view = Object.hasOwn(viewNames, requested) ? requested : 'send';
  if (view === state.view) return;
  const changingView = state.view !== '';
  if (state.view === 'gallery') clearGallery();
  state.view = view;
  for (const key of Object.keys(viewNames)) byId(key).hidden = key !== view;
  document.querySelectorAll('[data-view]').forEach((link) => {
    if (link.dataset.view === view) link.setAttribute('aria-current', 'page');
    else link.removeAttribute('aria-current');
  });
  document.title = `${viewNames[view]} · Stillframe`;
  if (view === 'gallery') loadGallery();
  if (changingView) byId(`${view}-title`).focus({ preventScroll: true });
  window.scrollTo(0, 0);
}

document.querySelector('.skip-link').addEventListener('click', (event) => {
  event.preventDefault();
  byId('workspace').focus();
});
byId('caption').addEventListener('input', updateCaptionCount);
byId('fit').addEventListener('change', updateFramePreview);
for (const id of ['send-frame', 'gallery-frame']) {
  byId(id).addEventListener('change', (event) => setFrame(event.currentTarget.value));
}
for (const id of ['choose-files', 'add-files']) {
  byId(id).addEventListener('click', () => byId('files').click());
}
byId('files').addEventListener('change', (event) => {
  const input = event.currentTarget;
  addFiles([...input.files]);
  input.value = '';
});
const dropZone = byId('drop-zone');
dropZone.addEventListener('dragover', (event) => {
  if (!event.dataTransfer.types.includes('Files')) return;
  event.preventDefault();
  event.dataTransfer.dropEffect = state.sending ? 'none' : 'copy';
  dropZone.classList.toggle('dragging', !state.sending);
});
dropZone.addEventListener('dragleave', (event) => {
  if (!dropZone.contains(event.relatedTarget)) dropZone.classList.remove('dragging');
});
dropZone.addEventListener('drop', (event) => {
  event.preventDefault();
  dropZone.classList.remove('dragging');
  addFiles([...event.dataTransfer.files]);
});
byId('send-photos').addEventListener('click', sendPhotos);
byId('refresh-gallery').addEventListener('click', loadGallery);
byId('load-more').addEventListener('click', addGalleryPage);
byId('download-photo').addEventListener('click', () => photoAction('download'));
byId('display-photo').addEventListener('click', () => photoAction('display'));
byId('delete-photo').addEventListener('click', () => photoAction('delete'));
byId('pair-dialog').addEventListener('cancel', (event) => { if (state.pairing) event.preventDefault(); });
byId('photo-dialog').addEventListener('cancel', (event) => { if (state.photoBusy) event.preventDefault(); });
byId('photo-dialog').addEventListener('close', () => {
  state.openedPhoto = null;
  byId('photo-preview').removeAttribute('src');
});
document.querySelectorAll('[data-pair]').forEach((control) => control.addEventListener('click', openPair));
document.querySelectorAll('[data-close]').forEach((control) => {
  control.addEventListener('click', () => control.closest('dialog').close());
});
window.addEventListener('hashchange', navigate);
navigate();
refreshFrames(saved('stillframe-frame')).catch((error) => status('send-status', error.message, true));
