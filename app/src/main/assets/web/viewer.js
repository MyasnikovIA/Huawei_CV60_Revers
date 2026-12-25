(function () {
    'use strict';

    var state = {
        photos: [],
        videos: [],
        tours: [],
        byName: new Map(),
        sceneIdByName: new Map(),
        nameBySceneId: new Map(),
        viewer: null,
        currentName: null,
        editMode: false,
        infoOpen: false,
        filterTour: '',
        search: '',
        reloadToken: 0,
        rebuilding: false,
        busy: false,
        toastTimer: 0
    };

    var els = {};

    document.addEventListener('DOMContentLoaded', init);

    function init() {
        els = {
            search: document.getElementById('search'),
            tourFilter: document.getElementById('tourFilter'),
            fileList: document.getElementById('fileList'),
            videoSection: document.getElementById('videoSection'),
            videoList: document.getElementById('videoList'),
            viewer: document.getElementById('viewer'),
            currentTitle: document.getElementById('currentTitle'),
            currentSub: document.getElementById('currentSub'),
            infoToggle: document.getElementById('infoToggle'),
            refreshButton: document.getElementById('refreshButton'),
            editToggle: document.getElementById('editToggle'),
            loading: document.getElementById('loading'),
            infoPanel: document.getElementById('infoPanel'),
            infoBody: document.getElementById('infoBody'),
            infoClose: document.getElementById('infoClose'),
            editPanel: document.getElementById('editPanel'),
            editClose: document.getElementById('editClose'),
            targetSelect: document.getElementById('targetSelect'),
            targetYaw: document.getElementById('targetYaw'),
            targetPitch: document.getElementById('targetPitch'),
            addHotspot: document.getElementById('addHotspot'),
            saveView: document.getElementById('saveView'),
            hotspotList: document.getElementById('hotspotList'),
            toast: document.getElementById('toast')
        };

        els.search.addEventListener('input', function () {
            state.search = els.search.value || '';
            renderSidebar();
        });
        els.tourFilter.addEventListener('change', function () {
            state.filterTour = els.tourFilter.value || '';
            renderSidebar();
        });
        els.infoToggle.addEventListener('click', function () {
            state.infoOpen = !state.infoOpen;
            syncInfoVisibility();
            renderInfo(currentPhoto());
        });
        els.infoClose.addEventListener('click', function () {
            state.infoOpen = false;
            syncInfoVisibility();
        });
        els.refreshButton.addEventListener('click', function () {
            reloadPreservingView();
        });
        els.editToggle.addEventListener('click', function () {
            setEditMode(!state.editMode);
        });
        els.editClose.addEventListener('click', function () {
            setEditMode(false);
        });
        els.targetSelect.addEventListener('change', function () {
            fillTargetInputs();
            syncButtons();
        });
        els.addHotspot.addEventListener('click', addHotspot);
        els.saveView.addEventListener('click', saveCurrentView);

        syncInfoVisibility();
        syncButtons();
        reloadLibrary({});
    }

    function currentPhoto() {
        return state.currentName ? state.byName.get(state.currentName) : null;
    }

    function paintSidebar() {
        // Kept as a separate name for callers that only need the list.
        renderSidebar();
    }

    function setLoading(visible) {
        if (els.loading) {
            els.loading.classList.toggle('hidden', !visible);
        }
    }

    function showToast(message, error) {
        if (!els.toast) {
            return;
        }
        els.toast.textContent = message;
        els.toast.classList.toggle('error', Boolean(error));
        els.toast.classList.remove('hidden');
        window.clearTimeout(state.toastTimer);
        state.toastTimer = window.setTimeout(function () {
            els.toast.classList.add('hidden');
        }, 4200);
    }

    async function reloadLibrary(options) {
        options = options || {};
        var token = ++state.reloadToken;
        setLoading(true);
        try {
            var response = await fetch('/api/library', { cache: 'no-store' });
            if (!response.ok) {
                throw new Error('HTTP ' + response.status);
            }
            var data = await response.json();
            if (token !== state.reloadToken) {
                return;
            }
            state.photos = Array.isArray(data.photos) ? data.photos : [];
            state.videos = Array.isArray(data.videos) ? data.videos : [];
            state.tours = Array.isArray(data.tours) ? data.tours : [];
            state.byName.clear();
            state.photos.forEach(function (photo) {
                state.byName.set(photo.name, photo);
            });

            var initialName = options.initialName;
            if (!initialName || !state.byName.has(initialName)) {
                if (state.currentName && state.byName.has(state.currentName)) {
                    initialName = state.currentName;
                }
            }
            if (!initialName || !state.byName.has(initialName)) {
                var queryName = queryPhotoName();
                if (queryName && state.byName.has(queryName)) {
                    initialName = queryName;
                }
            }
            if (!initialName || !state.byName.has(initialName)) {
                initialName = state.photos.length ? state.photos[0].name : null;
            }
            state.currentName = initialName;
            renderTourFilter();
            renderSidebar();
            createViewer(initialName, options.startYaw, options.startPitch, options.startHfov);
        } catch (error) {
            if (token !== state.reloadToken) {
                return;
            }
            showToast('Не удалось загрузить список: ' + describeError(error), true);
            if (!state.viewer) {
                showEmpty('Нет связи с локальным HTTP-сервером.');
            }
        } finally {
            if (token === state.reloadToken) {
                setLoading(false);
            }
        }
    }

    async function reloadPreservingView() {
        if (state.busy) {
            return;
        }
        var yaw;
        var pitch;
        var hfov;
        if (state.viewer) {
            try {
                yaw = state.viewer.getYaw();
                pitch = state.viewer.getPitch();
                hfov = state.viewer.getHfov();
            } catch (ignored) {
            }
        }
        await reloadLibrary({
            initialName: state.currentName,
            startYaw: yaw,
            startPitch: pitch,
            startHfov: hfov
        });
    }

    function createViewer(initialName, startYaw, startPitch, startHfov) {
        state.rebuilding = true;
        if (state.viewer) {
            try {
                state.viewer.destroy();
            } catch (ignored) {
            }
            state.viewer = null;
        }
        if (els.viewer) {
            els.viewer.innerHTML = '';
        }
        state.sceneIdByName.clear();
        state.nameBySceneId.clear();

        if (!state.photos.length) {
            state.currentName = null;
            state.rebuilding = false;
            showEmpty('Пока нет панорамных снимков. Сделайте фото в приложении CV60.');
            updateCurrent(null, false);
            return;
        }

        if (!initialName || !state.byName.has(initialName)) {
            initialName = state.photos[0].name;
        }
        state.photos.forEach(function (photo, index) {
            var sceneId = 'scene_' + index;
            state.sceneIdByName.set(photo.name, sceneId);
            state.nameBySceneId.set(sceneId, photo.name);
        });

        var scenes = {};
        state.photos.forEach(function (photo) {
            var meta = photo.metadata || {};
            var sceneId = state.sceneIdByName.get(photo.name);
            var yaw = finiteNumber(meta.yawCam, 0);
            var pitch = finiteNumber(meta.pitchCam, 0);
            var hfov = 100;
            if (photo.name === initialName) {
                if (isFiniteNumber(startYaw)) {
                    yaw = startYaw;
                }
                if (isFiniteNumber(startPitch)) {
                    pitch = startPitch;
                }
                if (isFiniteNumber(startHfov)) {
                    hfov = startHfov;
                }
            }
            scenes[sceneId] = {
                type: 'equirectangular',
                panorama: photo.url,
                yaw: yaw,
                pitch: pitch,
                hfov: hfov,
                autoLoad: true,
                hotSpots: buildPannellumHotspots(photo)
            };
        });

        var initialSceneId = state.sceneIdByName.get(initialName);
        var config = {
            default: {
                firstScene: initialSceneId,
                sceneFadeDuration: 700
            },
            scenes: scenes,
            showControls: true,
            showZoomCtrl: true,
            showFullscreenCtrl: true,
            compass: false,
            hotSpotDebug: false,
            hotPointDebug: false,
            draggable: true,
            mouseZoom: true,
            doubleClickZoom: true
        };

        if (typeof window.pannellum === 'undefined') {
            state.rebuilding = false;
            showEmpty('Библиотека Pannellum не загрузилась.');
            updateCurrent(initialName, false);
            return;
        }

        try {
            state.viewer = window.pannellum.viewer('viewer', config);
            state.viewer.on('scenechange', function (event) {
                if (state.rebuilding) {
                    return;
                }
                var sceneId = typeof event === 'string'
                    ? event : (event && event.sceneId);
                var name = state.nameBySceneId.get(sceneId);
                if (name) {
                    updateCurrent(name, true);
                }
            });
        } catch (error) {
            state.viewer = null;
            state.rebuilding = false;
            showEmpty('Pannellum: ' + describeError(error));
            updateCurrent(initialName, false);
            return;
        }
        state.rebuilding = false;
        updateCurrent(initialName, false);
    }

    function showEmpty(message) {
        if (!els.viewer) {
            return;
        }
        els.viewer.innerHTML = '';
        var div = document.createElement('div');
        div.className = 'viewer-empty';
        div.textContent = message;
        els.viewer.appendChild(div);
    }

    function buildPannellumHotspots(photo) {
        var result = [];
        var meta = photo && photo.metadata ? photo.metadata : {};
        var hotspots = Array.isArray(meta.hotSpots) ? meta.hotSpots : [];
        hotspots.forEach(function (hotspot) {
            if (!hotspot) {
                return;
            }
            var targetName = targetNameOf(hotspot);
            if (!targetName || targetName === photo.name) {
                return;
            }
            var targetSceneId = state.sceneIdByName.get(targetName);
            if (!targetSceneId) {
                return;
            }
            var targetPitch = numberOr(hotspot.targetPitch, 0);
            var targetYaw = numberOr(hotspot.targetYaw, 0);
            var text = hotspot.text || hotspot.name || ('Переход к ' + targetName);
            result.push({
                pitch: numberOr(hotspot.pitch, 0),
                yaw: numberOr(hotspot.yaw, 0),
                type: 'scene',
                text: String(text),
                sceneId: targetSceneId,
                point_pitch: targetPitch,
                point_yaw: targetYaw,
                targetPitch: targetPitch,
                targetYaw: targetYaw,
                targetHfov: 100
            });
        });
        return result;
    }

    function updateCurrent(name, updateUrl) {
        state.currentName = name || null;
        var photo = currentPhoto();
        if (photo) {
            els.currentTitle.textContent = photo.name;
            document.title = 'CV60 · ' + photo.name;
        } else {
            els.currentTitle.textContent = 'Панорамы';
            document.title = 'CV60 · Панорамы';
        }
        els.currentSub.textContent = subtitle(photo);
        updateActiveItem();
        renderInfo(photo);
        renderTargetSelect(photo);
        renderHotspotList(photo);
        if (updateUrl !== false) {
            updatePhotoUrl(name);
        }
        syncButtons();
    }

    function updateActiveItem() {
        if (!els.fileList) {
            return;
        }
        var items = els.fileList.querySelectorAll('.file-item');
        for (var i = 0; i < items.length; i++) {
            var item = items[i];
            item.classList.toggle('active',
                state.currentName !== null && item.getAttribute('data-name') === state.currentName);
        }
    }

    function showPhoto(name) {
        if (!state.byName.has(name)) {
            return;
        }
        if (!state.viewer) {
            reloadLibrary({ initialName: name });
            return;
        }
        var sceneId = state.sceneIdByName.get(name);
        if (!sceneId) {
            return;
        }
        try {
            state.viewer.loadScene(sceneId);
        } catch (error) {
            showToast('Не удалось открыть панораму: ' + describeError(error), true);
        }
        updateCurrent(name, true);
    }

    function updatePhotoUrl(name) {
        try {
            var url = new URL(window.location.href);
            if (name) {
                url.searchParams.set('photo', name);
            } else {
                url.searchParams.delete('photo');
            }
            window.history.replaceState(null, '', url.pathname + url.search + url.hash);
        } catch (ignored) {
        }
    }

    function queryPhotoName() {
        var raw;
        try {
            raw = new URLSearchParams(window.location.search).get('photo');
        } catch (ignored) {
            return null;
        }
        if (!raw) {
            return null;
        }
        return nameFromUrl(raw);
    }

    function nameFromUrl(raw) {
        var value = String(raw);
        var parsed;
        try {
            parsed = new URL(value, window.location.href);
        } catch (ignored) {
            return null;
        }
        var path = parsed.pathname || '';
        var last = path.substring(path.lastIndexOf('/') + 1);
        try {
            return decodeURIComponent(last);
        } catch (ignored) {
            return last;
        }
    }

    function targetNameOf(hotspot) {
        if (!hotspot) {
            return null;
        }
        var direct = hotspot.panorama_file;
        if (typeof direct === 'string' && direct.length) {
            if (state.byName.has(direct)) {
                return direct;
            }
            var clean = direct.substring(direct.lastIndexOf('/') + 1);
            if (state.byName.has(clean)) {
                return clean;
            }
            try {
                var decoded = decodeURIComponent(clean);
                if (state.byName.has(decoded)) {
                    return decoded;
                }
            } catch (ignored) {
            }
            return clean;
        }
        var url = hotspot.panorama_url;
        if (!url) {
            return null;
        }
        var byUrl = nameFromUrl(url);
        if (byUrl && state.byName.has(byUrl)) {
            return byUrl;
        }
        return byUrl;
    }

    function renderTourFilter() {
        var select = els.tourFilter;
        select.innerHTML = '';
        var all = document.createElement('option');
        all.value = '';
        all.textContent = 'Все туры';
        select.appendChild(all);

        var tourIds = new Map();
        state.tours.forEach(function (tour) {
            if (!tour) {
                return;
            }
            var id = tour.id || tour.tourId;
            if (typeof id === 'string' && id.length) {
                tourIds.set(id, {
                    id: id,
                    date: tour.createdAt,
                    count: Array.isArray(tour.scenes) ? tour.scenes.length : 0
                });
            }
        });
        state.photos.forEach(function (photo) {
            var tour = photo.metadata && photo.metadata.tour;
            if (tour && typeof tour.id === 'string' && tour.id.length && !tourIds.has(tour.id)) {
                var count = 0;
                state.photos.forEach(function (candidate) {
                    if (candidate.metadata && candidate.metadata.tour
                            && candidate.metadata.tour.id === tour.id) {
                        count++;
                    }
                });
                tourIds.set(tour.id, { id: tour.id, date: null, count: count });
            }
        });

        var sorted = Array.from(tourIds.values());
        sorted.sort(function (left, right) {
            return timestampOfTour(right.id, right.date) - timestampOfTour(left.id, left.date);
        });
        sorted.forEach(function (info) {
            var option = document.createElement('option');
            option.value = info.id;
            option.textContent = tourLabel(info);
            select.appendChild(option);
        });
        if (!tourIds.has(state.filterTour)) {
            state.filterTour = '';
        }
        select.value = state.filterTour;
    }

    function tourLabel(info) {
        var label = info.id;
        var timestamp = timestampOfTour(info.id, info.date);
        if (timestamp > 0) {
            label = 'Тур ' + new Date(timestamp).toLocaleString('ru-RU', {
                day: '2-digit',
                month: '2-digit',
                year: '2-digit',
                hour: '2-digit',
                minute: '2-digit'
            });
        }
        if (info.count) {
            label += ' · ' + info.count;
        }
        return label;
    }

    function timestampOfTour(id, date) {
        if (typeof id === 'string' && id.indexOf('tour_') === 0) {
            var parsed = Number(id.substring(5));
            if (Number.isFinite(parsed)) {
                return parsed;
            }
        }
        if (date) {
            var parsedDate = new Date(date).getTime();
            if (Number.isFinite(parsedDate)) {
                return parsedDate;
            }
        }
        return 0;
    }

    function renderSidebar() {
        if (!els.fileList) {
            return;
        }
        var query = (state.search || '').trim().toLowerCase();
        var filtered = state.photos.filter(function (photo) {
            var meta = photo.metadata || {};
            if (state.filterTour) {
                if (!meta.tour || meta.tour.id !== state.filterTour) {
                    return false;
                }
            }
            if (query && photo.name.toLowerCase().indexOf(query) === -1) {
                return false;
            }
            return true;
        });
        els.fileList.innerHTML = '';
        if (!filtered.length) {
            var empty = document.createElement('div');
            empty.className = 'empty-side';
            empty.textContent = state.photos.length
                ? 'Нет файлов по выбранному фильтру.'
                : 'Фото пока нет. Сделайте снимок в приложении — он появится здесь автоматически после обновления.';
            els.fileList.appendChild(empty);
        } else {
            filtered.forEach(function (photo) {
                els.fileList.appendChild(buildFileItem(photo));
            });
        }
        renderVideoList();
    }

    function buildFileItem(photo) {
        var item = document.createElement('button');
        item.type = 'button';
        item.className = 'file-item';
        item.setAttribute('data-name', photo.name);
        item.title = photo.name;
        if (photo.name === state.currentName) {
            item.classList.add('active');
        }
        var icon = document.createElement('span');
        icon.className = 'file-icon';
        icon.textContent = '360';
        item.appendChild(icon);

        var text = document.createElement('span');
        text.className = 'file-text';
        var name = document.createElement('span');
        name.className = 'file-name';
        name.textContent = photo.name;
        text.appendChild(name);

        var sub = document.createElement('span');
        sub.className = 'file-sub';
        var meta = photo.metadata || {};
        addFileDetail(sub, shortDate(meta.capturedAt || photo.mtime));
        if (meta.tour && meta.tour.id) {
            addFileDetail(sub, 'Тур ' + (numberOr(meta.tour.index, 0) + 1), true);
        }
        if (meta.headingAvailable) {
            addFileDetail(sub, 'H ' + Math.round(numberOr(meta.heading, 0)) + '°');
        }
        if (meta.gpsValid) {
            addFileDetail(sub, 'GPS');
        }
        if (!sub.childNodes.length) {
            addFileDetail(sub, formatBytes(photo.size));
        }
        text.appendChild(sub);
        item.appendChild(text);
        item.addEventListener('click', function () {
            showPhoto(photo.name);
        });
        return item;
    }

    function addFileDetail(parent, value, badge) {
        if (value === undefined || value === null || value === '') {
            return;
        }
        var span = document.createElement('span');
        if (badge) {
            span.className = 'badge';
        }
        span.textContent = String(value);
        parent.appendChild(span);
    }

    function renderVideoList() {
        if (!els.videoSection || !els.videoList) {
            return;
        }
        if (!state.videos.length) {
            els.videoSection.classList.add('hidden');
            els.videoList.innerHTML = '';
            return;
        }
        els.videoSection.classList.remove('hidden');
        els.videoList.innerHTML = '';
        state.videos.forEach(function (video) {
            var link = document.createElement('a');
            link.href = '/files/' + encodeURIComponent(video.name);
            link.target = '_blank';
            link.rel = 'noopener';
            link.textContent = video.name;
            link.title = 'Открыть видео: ' + video.name;
            els.videoList.appendChild(link);
        });
    }

    function renderTargetSelect(photo) {
        if (!els.targetSelect) {
            return;
        }
        var previous = els.targetSelect.value;
        els.targetSelect.innerHTML = '';
        if (!photo) {
            var empty = document.createElement('option');
            empty.value = '';
            empty.textContent = 'Нет выбранной панорамы';
            els.targetSelect.appendChild(empty);
            els.targetSelect.disabled = true;
            disableTargetInputs(true);
            syncButtons();
            return;
        }
        var targets = state.photos.filter(function (candidate) {
            return candidate.name !== photo.name;
        });
        if (!targets.length) {
            var none = document.createElement('option');
            none.value = '';
            none.textContent = 'Нет других панорам';
            els.targetSelect.appendChild(none);
            els.targetSelect.disabled = true;
            disableTargetInputs(true);
            els.targetYaw.value = '0';
            els.targetPitch.value = '0';
            syncButtons();
            return;
        }
        targets.forEach(function (target) {
            var option = document.createElement('option');
            option.value = target.name;
            option.textContent = target.name;
            els.targetSelect.appendChild(option);
        });
        els.targetSelect.disabled = false;
        disableTargetInputs(false);
        if (previous && previous !== photo.name && state.byName.has(previous)) {
            els.targetSelect.value = previous;
        } else {
            els.targetSelect.value = targets[0].name;
        }
        fillTargetInputs();
        syncButtons();
    }

    function disableTargetInputs(disabled) {
        els.targetYaw.disabled = disabled;
        els.targetPitch.disabled = disabled;
    }

    function fillTargetInputs() {
        if (!els.targetSelect || !els.targetSelect.value) {
            if (els.targetYaw) {
                els.targetYaw.value = '0';
            }
            if (els.targetPitch) {
                els.targetPitch.value = '0';
            }
            return;
        }
        var target = state.byName.get(els.targetSelect.value);
        var meta = target && target.metadata ? target.metadata : {};
        els.targetYaw.value = formatInput(numberOr(meta.yawCam, 0));
        els.targetPitch.value = formatInput(numberOr(meta.pitchCam, 0));
    }

    function renderHotspotList(photo) {
        if (!els.hotspotList) {
            return;
        }
        els.hotspotList.innerHTML = '';
        var meta = photo && photo.metadata ? photo.metadata : {};
        var hotspots = Array.isArray(meta.hotSpots) ? meta.hotSpots : [];
        if (!hotspots.length) {
            var empty = document.createElement('div');
            empty.className = 'hotspot-empty';
            empty.textContent = 'У этой панорамы пока нет точек перехода.';
            els.hotspotList.appendChild(empty);
            return;
        }
        hotspots.forEach(function (hotspot, index) {
            if (!hotspot) {
                return;
            }
            var row = document.createElement('div');
            row.className = 'hotspot-item';
            var info = document.createElement('div');
            info.className = 'hotspot-info';
            var target = document.createElement('span');
            target.className = 'target';
            var targetName = targetNameOf(hotspot) || 'URL';
            target.textContent = '→ ' + targetName;
            target.title = targetName;
            var coords = document.createElement('span');
            coords.className = 'coords';
            coords.textContent = 'вид ' + formatDegrees(hotspot.yaw)
                + '°/' + formatDegrees(hotspot.pitch)
                + '° → цель ' + formatDegrees(hotspot.targetYaw)
                + '°/' + formatDegrees(hotspot.targetPitch) + '°';
            info.appendChild(target);
            info.appendChild(coords);
            row.appendChild(info);
            var remove = document.createElement('button');
            remove.type = 'button';
            remove.textContent = 'Удалить';
            remove.addEventListener('click', function () {
                removeHotspotAt(index);
            });
            row.appendChild(remove);
            els.hotspotList.appendChild(row);
        });
    }

    async function addHotspot() {
        if (state.busy) {
            return;
        }
        var photo = currentPhoto();
        if (!photo || !state.viewer) {
            showToast('Сначала откройте панораму.', true);
            return;
        }
        var targetName = els.targetSelect.value;
        if (!targetName || targetName === photo.name) {
            showToast('Выберите другую панораму как цель.', true);
            return;
        }
        var yaw;
        var pitch;
        try {
            yaw = state.viewer.getYaw();
            pitch = state.viewer.getPitch();
        } catch (error) {
            showToast('Не удалось определить направление взгляда.', true);
            return;
        }
        var targetYaw = numberOr(parseFloat(els.targetYaw.value), 0);
        var targetPitch = numberOr(parseFloat(els.targetPitch.value), 0);
        var meta = cloneObject(photo.metadata || {});
        if (!Array.isArray(meta.hotSpots)) {
            meta.hotSpots = [];
        }
        meta.hotSpots.push({
            id: Date.now(),
            name: 'Переход к ' + targetName,
            type: 'scene',
            text: 'Точка перехода',
            pitch: Math.min(pitch, -10),
            yaw: yaw,
            targetPitch: targetPitch,
            targetYaw: targetYaw,
            panorama_url: window.location.origin + '/files/' + encodeURIComponent(targetName),
            panorama_file: targetName,
            createdAt: new Date().toISOString(),
            manual: true
        });
        state.busy = true;
        syncButtons();
        try {
            await saveJson(photo, meta);
            showToast('Переход добавлен.');
            await reloadPreservingView();
        } catch (error) {
            showToast('Не удалось сохранить переход: ' + describeError(error), true);
        } finally {
            state.busy = false;
            syncButtons();
        }
    }

    async function removeHotspotAt(index) {
        if (state.busy) {
            return;
        }
        var photo = currentPhoto();
        if (!photo) {
            return;
        }
        var meta = cloneObject(photo.metadata || {});
        var hotspots = Array.isArray(meta.hotSpots) ? meta.hotSpots : [];
        if (index < 0 || index >= hotspots.length) {
            return;
        }
        var removed = hotspots[index];
        var targetName = targetNameOf(removed);
        if (!window.confirm('Удалить переход' + (targetName ? ' к ' + targetName : '') + '?')) {
            return;
        }
        hotspots.splice(index, 1);
        meta.hotSpots = hotspots;
        state.busy = true;
        syncButtons();
        try {
            await saveJson(photo, meta);
            if (targetName && targetName !== photo.name && state.byName.has(targetName)) {
                var target = state.byName.get(targetName);
                var targetMeta = cloneObject(target.metadata || {});
                var targetHotspots = Array.isArray(targetMeta.hotSpots)
                    ? targetMeta.hotSpots : [];
                var before = targetHotspots.length;
                targetMeta.hotSpots = targetHotspots.filter(function (candidate) {
                    return targetNameOf(candidate) !== photo.name;
                });
                if (targetMeta.hotSpots.length !== before) {
                    await saveJson(target, targetMeta);
                }
            }
            showToast('Переход удалён.');
            await reloadPreservingView();
        } catch (error) {
            showToast('Не удалось удалить переход: ' + describeError(error), true);
        } finally {
            state.busy = false;
            syncButtons();
        }
    }

    async function saveCurrentView() {
        if (state.busy) {
            return;
        }
        var photo = currentPhoto();
        if (!photo || !state.viewer) {
            return;
        }
        var meta = cloneObject(photo.metadata || {});
        try {
            meta.yawCam = state.viewer.getYaw();
            meta.pitchCam = state.viewer.getPitch();
        } catch (error) {
            showToast('Не удалось определить направление взгляда.', true);
            return;
        }
        state.busy = true;
        syncButtons();
        try {
            await saveJson(photo, meta);
            showToast('Начальный вид сохранён.');
            await reloadPreservingView();
        } catch (error) {
            showToast('Не удалось сохранить вид: ' + describeError(error), true);
        } finally {
            state.busy = false;
            syncButtons();
        }
    }

    async function saveJson(photo, metadata) {
        var jsonName = jsonNameOf(photo);
        if (!jsonName) {
            throw new Error('Не найдено имя JSON');
        }
        metadata.updatedAt = new Date().toISOString();
        var response = await fetch('/files/' + encodeURIComponent(jsonName), {
            method: 'PUT',
            headers: { 'Content-Type': 'application/json' },
            body: JSON.stringify(metadata, null, 2)
        });
        if (!response.ok) {
            var text = '';
            try {
                text = await response.text();
            } catch (ignored) {
            }
            throw new Error('HTTP ' + response.status + (text ? ': ' + text : ''));
        }
        var result = {};
        try {
            result = await response.json();
        } catch (ignored) {
        }
        if (result && result.xmp === false) {
            showToast('JSON сохранён, но XMP в JPEG не обновлён.', true);
        }
        return result;
    }

    function jsonNameOf(photo) {
        if (!photo) {
            return null;
        }
        if (photo.json) {
            return photo.json;
        }
        if (photo.jsonUrl) {
            var last = photo.jsonUrl.split('/').pop();
            try {
                return decodeURIComponent(last);
            } catch (ignored) {
                return last;
            }
        }
        return String(photo.name).replace(/\.[^.]+$/, '.json');
    }

    function renderInfo(photo) {
        if (!els.infoBody) {
            return;
        }
        els.infoBody.innerHTML = '';
        var grid = document.createElement('div');
        grid.className = 'info-grid';
        els.infoBody.appendChild(grid);
        if (!photo) {
            addInfoRow(grid, 'Файл', '—');
            return;
        }
        var meta = photo.metadata || {};
        addInfoRow(grid, 'Файл', photo.name);
        addInfoRow(grid, 'Размер', formatBytes(photo.size));
        if (meta.width || meta.height) {
            addInfoRow(grid, 'Кадр', numberOr(meta.width, 0) + ' × ' + numberOr(meta.height, 0));
        }
        addInfoRow(grid, 'Снято', formatDate(meta.capturedAt || photo.mtime));
        if (meta.deviceName) {
            addInfoRow(grid, 'Устройство', meta.deviceName);
        }
        if (meta.headingAvailable) {
            addInfoRow(grid, 'Компас', formatDegrees(meta.heading) + '° ('
                + (meta.headingReference || '—') + ') · наклон '
                + formatDegrees(meta.pitch) + '° / ' + formatDegrees(meta.roll) + '°');
        } else {
            addInfoRow(grid, 'Компас', 'нет данных');
        }
        var gps = meta.gps || {};
        if (meta.gpsValid) {
            addInfoRow(grid, 'GPS', numberOr(meta.latitude, 0).toFixed(7) + ', '
                + numberOr(meta.longitude, 0).toFixed(7)
                + (gps.accuracyM !== undefined && gps.accuracyM !== null
                    ? ' · ±' + formatDegrees(gps.accuracyM) + ' м' : ''));
        } else {
            addInfoRow(grid, 'GPS', 'нет');
        }
        var position = meta.position || {};
        if (position.source) {
            addInfoRow(grid, 'Позиция', position.source
                + ' · шаги ' + numberOr(position.steps, 0)
                + ' · ' + formatDegrees(position.travelledM) + ' м');
        }
        if (meta.steps !== undefined) {
            addInfoRow(grid, 'Шаги', String(numberOr(meta.steps, 0)));
        }
        if (meta.tour && meta.tour.id) {
            var tourText = meta.tour.id + ' · ' + (numberOr(meta.tour.index, 0) + 1);
            if (meta.tour.next) {
                tourText += ' · → ' + meta.tour.next;
            }
            if (meta.tour.previous) {
                tourText += ' · ← ' + meta.tour.previous;
            }
            addInfoRow(grid, 'Тур', tourText);
        }
        addInfoRow(grid, 'Переходы', String(Array.isArray(meta.hotSpots)
            ? meta.hotSpots.length : 0));
        var jsonName = jsonNameOf(photo);
        if (jsonName) {
            var link = document.createElement('a');
            link.href = '/files/' + encodeURIComponent(jsonName);
            link.target = '_blank';
            link.rel = 'noopener';
            link.textContent = jsonName;
            addInfoRow(grid, 'JSON', link);
        }
    }

    function addInfoRow(grid, label, value) {
        var labelEl = document.createElement('div');
        labelEl.className = 'info-label';
        labelEl.textContent = label;
        var valueEl = document.createElement('div');
        valueEl.className = 'info-value';
        if (value instanceof Node) {
            valueEl.appendChild(value);
        } else {
            valueEl.textContent = value === undefined || value === null ? '—' : String(value);
        }
        grid.appendChild(labelEl);
        grid.appendChild(valueEl);
    }

    function subtitle(photo) {
        if (!photo) {
            return '';
        }
        var meta = photo.metadata || {};
        var parts = [];
        if (meta.tour && meta.tour.id) {
            parts.push('Тур ' + (numberOr(meta.tour.index, 0) + 1));
        }
        if (meta.capturedAt) {
            parts.push(shortDate(meta.capturedAt));
        }
        if (meta.headingAvailable) {
            parts.push('H ' + Math.round(numberOr(meta.heading, 0)) + '°');
        }
        if (meta.gpsValid) {
            parts.push('GPS');
        }
        return parts.join(' · ');
    }

    function setEditMode(enabled) {
        state.editMode = Boolean(enabled) && Boolean(currentPhoto());
        els.editPanel.classList.toggle('hidden', !state.editMode);
        els.editToggle.textContent = state.editMode ? 'Готово' : 'Редактировать точки';
        if (state.editMode) {
            renderTargetSelect(currentPhoto());
            renderHotspotList(currentPhoto());
        }
        syncButtons();
    }

    function syncInfoVisibility() {
        if (!els.infoPanel) {
            return;
        }
        els.infoPanel.classList.toggle('hidden', !state.infoOpen);
        if (els.infoToggle) {
            els.infoToggle.textContent = state.infoOpen ? 'Скрыть инфо' : 'Инфо';
        }
    }

    function syncButtons() {
        if (!els.editToggle) {
            return;
        }
        var hasPhoto = Boolean(currentPhoto());
        var hasTarget = Boolean(els.targetSelect && els.targetSelect.value
            && els.targetSelect.value !== state.currentName);
        els.addHotspot.disabled = state.busy || !hasPhoto || !hasTarget;
        els.saveView.disabled = state.busy || !hasPhoto;
        els.editToggle.disabled = state.busy || !state.photos.length;
        els.refreshButton.disabled = state.busy;
        if (!hasPhoto && state.editMode) {
            state.editMode = false;
            if (els.editPanel) {
                els.editPanel.classList.add('hidden');
            }
            if (els.editToggle) {
                els.editToggle.textContent = 'Редактировать точки';
            }
        }
    }

    function numberOr(value, fallback) {
        var n = Number(value);
        return Number.isFinite(n) ? n : fallback;
    }

    function finiteNumber(value, fallback) {
        return numberOr(value, fallback);
    }

    function isFiniteNumber(value) {
        return value !== undefined && value !== null && Number.isFinite(Number(value));
    }

    function formatInput(value) {
        return String(Math.round(numberOr(value, 0) * 100) / 100);
    }

    function formatDegrees(value) {
        return numberOr(value, 0).toFixed(1);
    }

    function formatBytes(size) {
        var bytes = Number(size);
        if (!Number.isFinite(bytes) || bytes <= 0) {
            return '—';
        }
        if (bytes >= 1024 * 1024) {
            return (bytes / (1024 * 1024)).toFixed(1) + ' МБ';
        }
        return Math.max(1, Math.round(bytes / 1024)) + ' КБ';
    }

    function formatDate(value) {
        if (!value) {
            return '—';
        }
        var date = new Date(value);
        if (isNaN(date.getTime())) {
            return String(value);
        }
        return date.toLocaleString('ru-RU', {
            day: '2-digit',
            month: '2-digit',
            year: 'numeric',
            hour: '2-digit',
            minute: '2-digit'
        });
    }

    function shortDate(value) {
        if (!value) {
            return '';
        }
        var date = new Date(value);
        if (isNaN(date.getTime())) {
            return '';
        }
        return date.toLocaleString('ru-RU', {
            day: '2-digit',
            month: '2-digit',
            hour: '2-digit',
            minute: '2-digit'
        });
    }

    function cloneObject(value) {
        return JSON.parse(JSON.stringify(value || {}));
    }

    function describeError(error) {
        if (!error) {
            return 'неизвестная ошибка';
        }
        return error.message || String(error);
    }
})();
