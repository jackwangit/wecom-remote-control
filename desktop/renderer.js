const net = require('net');
const { randomBytes } = require('node:crypto');
const { createInterface } = require('node:readline');
const { clipboard } = require('electron');
const { discoverPhones, pairChannel } = require('./lan');
const { adb, usbAction, requestProjection } = require('./usb');

const USB_VIDEO_PORT = 28765;
const USB_CONTROL_PORT = 28766;

const ipInput = document.getElementById('ip');
const pinInput = document.getElementById('lanPin');
const devices = document.getElementById('devices');
const discoverButton = document.getElementById('discover');
const discoveryStatus = document.getElementById('discoveryStatus');
const connectBtn = document.getElementById('connect');
const disconnectBtn = document.getElementById('disconnect');
const usbBtn = document.getElementById('usb');
const lockBtn = document.getElementById('lock');
const unlockBtn = document.getElementById('unlock');
const optionsToggle = document.getElementById('optionsToggle');
const remoteOptions = document.getElementById('remoteOptions');
const projectionDialog = document.getElementById('projectionDialog');
const projectionStatus = document.getElementById('projectionStatus');
const projectionConfirm = document.getElementById('projectionConfirm');
const projectionCancel = document.getElementById('projectionCancel');
const statusEl = document.getElementById('status');
const canvas = document.getElementById('screen');
const ctx = canvas.getContext('2d');
const stage = document.getElementById('stage');
const keyboardInput = document.getElementById('keyboardInput');
const keyboardButton = document.getElementById('kbd');
const keyboardPanel = document.getElementById('virtualKeyboard');
const keyboardDraft = document.getElementById('keyboardDraft');
const physicalKeyboard = document.getElementById('physicalKeyboard');
let composing = false;

function emojiCursor(emoji, hx, hy) {
	const svg = `<svg xmlns="http://www.w3.org/2000/svg" width="32" height="32"><text y="26" font-size="26">${emoji}</text></svg>`;
	return `url("data:image/svg+xml;utf8,${encodeURIComponent(svg)}") ${hx} ${hy}, auto`;
}
const HAND_CURSOR = emojiCursor('🖐', 6, 6);
const FINGER_CURSOR = emojiCursor('👆', 6, 6);
canvas.style.cursor = HAND_CURSOR;

let videoSocket = null;
let controlSocket = null;
let decoder = null;
let screenWidth = 1080;
let screenHeight = 2400;
let gotKey = false;
let timestamp = 0;
let frameCount = 0;

function setStatus(text) {
	statusEl.textContent = text;
	console.log('[status]', text);
}

function controlReady() {
	return controlSocket && !controlSocket.connecting && !controlSocket.destroyed;
}

function send(command) {
	console.log('[send]', command.type, 'socket=', controlSocket ? (controlSocket.destroyed ? 'destroyed' : 'ok') : 'null');
	if (!controlReady()) return false;
	controlSocket.write(JSON.stringify(command) + '\n');
	return true;
}

function stripStartCode(nal) {
	if (nal.length > 4 && nal[0] === 0 && nal[1] === 0 && nal[2] === 0 && nal[3] === 1) return nal.subarray(4);
	if (nal.length > 3 && nal[0] === 0 && nal[1] === 0 && nal[2] === 1) return nal.subarray(3);
	return nal;
}

function hex(byte) {
	return byte.toString(16).padStart(2, '0').toUpperCase();
}

function buildAvcC(sps, pps) {
	const out = new Uint8Array(11 + sps.length + pps.length);
	let i = 0;
	out[i++] = 1;
	out[i++] = sps[1];
	out[i++] = sps[2];
	out[i++] = sps[3];
	out[i++] = 0xff;
	out[i++] = 0xe1;
	out[i++] = (sps.length >> 8) & 0xff;
	out[i++] = sps.length & 0xff;
	out.set(sps, i); i += sps.length;
	out[i++] = 1;
	out[i++] = (pps.length >> 8) & 0xff;
	out[i++] = pps.length & 0xff;
	out.set(pps, i);
	return out;
}

function splitNals(frame) {
	const starts = [];
	for (let j = 0; j + 3 < frame.length; j++) {
		if (frame[j] === 0 && frame[j + 1] === 0 && frame[j + 2] === 0 && frame[j + 3] === 1) {
			starts.push({ pos: j, len: 4 }); j += 3;
		} else if (frame[j] === 0 && frame[j + 1] === 0 && frame[j + 2] === 1) {
			starts.push({ pos: j, len: 3 }); j += 2;
		}
	}
	const nals = [];
	for (let k = 0; k < starts.length; k++) {
		const start = starts[k].pos + starts[k].len;
		const end = k + 1 < starts.length ? starts[k + 1].pos : frame.length;
		nals.push(frame.subarray(start, end));
	}
	return nals;
}

function annexBToAvcc(frame) {
	const nals = splitNals(frame);
	let total = 0;
	for (const n of nals) total += 4 + n.length;
	const out = new Uint8Array(total);
	let o = 0;
	for (const n of nals) {
		out[o++] = (n.length >>> 24) & 0xff;
		out[o++] = (n.length >>> 16) & 0xff;
		out[o++] = (n.length >>> 8) & 0xff;
		out[o++] = n.length & 0xff;
		out.set(n, o); o += n.length;
	}
	return out;
}

function isKeyFrame(frame) {
	for (const n of splitNals(frame)) {
		const type = n[0] & 0x1f;
		if (type === 5 || type === 7) return true;
	}
	return false;
}

function initDecoder(sps, pps) {
	const codec = 'avc1.' + hex(sps[1]) + hex(sps[2]) + hex(sps[3]);
	closeDecoder();
	gotKey = false;
	decoder = new VideoDecoder({
		output: frame => {
			ctx.drawImage(frame, 0, 0, canvas.width, canvas.height);
			frame.close();
		},
		error: e => setStatus('解码错误: ' + e.message)
	});
	decoder.configure({ codec, description: buildAvcC(sps, pps), optimizeForLatency: true });
	setStatus('已连接 ' + canvas.width + 'x' + canvas.height + ' · 屏幕 ' + screenWidth + 'x' + screenHeight + ' · ' + codec);
}

function configureDecoder(config) {
	if (config.captureActive === false || !(config.width > 0 && config.height > 0)) {
		closeDecoder();
		ctx.clearRect(0, 0, canvas.width, canvas.height);
		setStatus('等待投屏授权。恢复入口在「连接与控制」');
		return;
	}
	screenWidth = config.screenWidth || 1080;
	screenHeight = config.screenHeight || 2400;
	if (canvas.width !== config.width) canvas.width = config.width;
	if (canvas.height !== config.height) canvas.height = config.height;
	if (config.sps && config.pps) {
		const sps = stripStartCode(Uint8Array.from(atob(config.sps), c => c.charCodeAt(0)));
		const pps = stripStartCode(Uint8Array.from(atob(config.pps), c => c.charCodeAt(0)));
		if (sps.length > 3) {
			initDecoder(sps, pps);
			return;
		}
	}
	setStatus('手机已授权，等待画面');
}

function extractParams(frame) {
	let sps = null;
	let pps = null;
	for (const n of splitNals(frame)) {
		const type = n[0] & 0x1f;
		if (type === 7) sps = n;
		else if (type === 8) pps = n;
	}
	return { sps, pps };
}

function handleFrame(payload) {
	frameCount++;
	const key = isKeyFrame(payload);
	if (!decoder || decoder.state !== 'configured') {
		if (!key) return;
		const params = extractParams(payload);
		if (!params.sps || !params.pps) {
			setStatus('等待关键帧参数');
			return;
		}
		initDecoder(params.sps, params.pps);
	}
	if (!gotKey) {
		if (!key) return;
		gotKey = true;
	}
	try {
		decoder.decode(new EncodedVideoChunk({
			type: key ? 'key' : 'delta',
			timestamp: timestamp++,
			data: annexBToAvcc(payload)
		}));
	} catch (e) {
		setStatus('解码异常: ' + e.message);
	}
}

let usbConnection = false;
let reconnectTimer = null;
let pairingAttempt = null;
let usbAttempt = null;
let projectionRequest = null;
let cancelLockRequest = null;

function closeDecoder() {
	if (decoder) {
		if (decoder.state !== 'closed') decoder.close();
		decoder = null;
	}
}

function cleanupSockets() {
	cancelLockRequest?.();
	if (videoSocket) { videoSocket.removeAllListeners(); videoSocket.destroy(); videoSocket = null; }
	if (controlSocket) { controlSocket.removeAllListeners(); controlSocket.destroy(); controlSocket = null; }
	closeDecoder();
}

function scheduleReconnect() {
	clearTimeout(reconnectTimer);
	reconnectTimer = setTimeout(openUsbSockets, 2000);
}

function attachSockets(video, control) {
	videoSocket = video;
	controlSocket = control;
	let buffer = Buffer.alloc(0);
	video.on('data', chunk => {
		buffer = Buffer.concat([buffer, chunk]);
		while (buffer.length >= 4) {
			const len = buffer.readUInt32BE(0);
			if (len < 1 || len > 8_000_000) {
				disconnect('视频数据无效，请重新连接');
				return;
			}
			if (buffer.length < 4 + len) break;
			const message = buffer.subarray(4, 4 + len);
			buffer = buffer.subarray(4 + len);
			const type = message[0];
			const payload = message.subarray(1);
			if (type === 0) {
				configureDecoder(JSON.parse(payload.toString('utf-8')));
			} else if (type === 1) {
				handleFrame(payload);
			}
		}
	});
	for (const socket of [video, control]) {
		socket.on('error', error => console.log('[socket]', error.message));
		socket.on('close', () => {
			if (usbConnection) {
				setStatus('USB 已断开，正在重连');
				scheduleReconnect();
			} else {
				disconnect('局域网连接已断开，请重新配对');
			}
		});
	}
}

function setConnectedControls(active) {
	connectBtn.disabled = active;
	usbBtn.disabled = active;
	disconnectBtn.disabled = !active;
	stage.classList.toggle('controls-connected', active);
}

function disconnect(message = '未连接') {
	usbConnection = false;
	usbAttempt = null;
	pairingAttempt?.abort();
	pairingAttempt = null;
	clearTimeout(reconnectTimer);
	cleanupSockets();
	keyboardInput.blur();
	setConnectedControls(false);
	setStatus(message);
}

function openUsbSockets() {
	cleanupSockets();
	const video = net.connect(USB_VIDEO_PORT, '127.0.0.1', () => setStatus('USB 已连接，等待画面'));
	const control = net.connect(USB_CONTROL_PORT, '127.0.0.1', () => { keyboardMessage.textContent = ''; });
	attachSockets(video, control);
}

async function connectUsb() {
	if (usbConnection && controlReady() && videoSocket && !videoSocket.destroyed) return true;
	if (usbAttempt) return false;
	const attempt = {};
	usbAttempt = attempt;
	setConnectedControls(true);
	setStatus('正在连接 USB');
	try {
		await adb('forward', 'tcp:28765', 'tcp:8765');
		await adb('forward', 'tcp:28766', 'tcp:8766');
		if (usbAttempt !== attempt) return false;
		clearTimeout(reconnectTimer);
		usbConnection = true;
		openUsbSockets();
		return true;
	} catch (error) {
		if (usbAttempt === attempt) disconnect(error.message);
		return false;
	} finally {
		if (usbAttempt === attempt) usbAttempt = null;
	}
}

async function connectLan() {
	const host = ipInput.value.trim();
	const pin = pinInput.value;
	if (!net.isIP(host)) {
		setStatus('请选择手机，或填写手机 IP 地址');
		return;
	}
	if (!/^[0-9]{4}$/.test(pin)) {
		setStatus('请输入手机端设置的四位配对码');
		pinInput.focus();
		return;
	}
	const attempt = new AbortController();
	pairingAttempt = attempt;
	setConnectedControls(true);
	setStatus('正在配对 ' + host);
	let control;
	let video;
	try {
		const pairedControl = await pairChannel(host, pin, 'control', attempt.signal);
		control = pairedControl.socket;
		video = (await pairChannel(host, pin, 'video', attempt.signal, pairedControl.fingerprint)).socket;
		if (attempt.signal.aborted || control.destroyed || video.destroyed) throw new Error('连接已关闭');
		attachSockets(video, control);
		control.write('{"type":"ready"}\n');
		video.write('{"type":"ready"}\n');
		pinInput.value = '';
		keyboardMessage.textContent = '';
		setStatus('局域网已配对，等待画面');
	} catch (error) {
		control?.destroy();
		video?.destroy();
		if (!attempt.signal.aborted) disconnect(error.message);
	} finally {
		if (pairingAttempt === attempt) pairingAttempt = null;
	}
}

async function findPhones() {
	discoverButton.disabled = true;
	discoveryStatus.textContent = '正在寻找已开启远程投屏的手机…';
	try {
		const found = await discoverPhones();
		devices.replaceChildren(new Option('选择局域网手机', ''));
		for (const { address, name } of found) devices.add(new Option(name + ' · ' + address, address));
		if (found.some(device => device.address === ipInput.value)) {
			devices.value = ipInput.value;
		} else if (found.length === 1 && !ipInput.value) {
			devices.value = found[0].address;
			ipInput.value = devices.value;
		}
		discoveryStatus.textContent = found.length ? '选择手机后输入四位配对码。'
			: '未找到手机。请确认同一局域网，且手机已设置配对码并开启远程投屏。';
	} catch (error) {
		discoveryStatus.textContent = '搜索失败，请重试或手动输入 IP。';
	} finally {
		discoverButton.disabled = false;
	}
}

let downPos = null;
let downTime = 0;
let moved = false;
let holdTimer = null;
let holdSent = false;

function toScreen(e) {
	const rect = canvas.getBoundingClientRect();
	return {
		x: (e.clientX - rect.left) * screenWidth / rect.width,
		y: (e.clientY - rect.top) * screenHeight / rect.height
	};
}

canvas.addEventListener('mousedown', e => {
	if (e.button !== 0) return;
	if (controlReady() && physicalKeyboard.getAttribute('aria-pressed') === 'true') {
		e.preventDefault();
		keyboardInput.focus({ preventScroll: true });
	}
	canvas.style.cursor = FINGER_CURSOR;
	downPos = toScreen(e);
	downTime = Date.now();
	moved = false;
	holdSent = false;
	holdTimer = setTimeout(() => {
		if (downPos && !moved) {
			send({ type: 'hold', x: downPos.x, y: downPos.y, duration: 600 });
			holdSent = true;
		}
	}, 500);
});

canvas.addEventListener('mousemove', e => {
	if (!downPos) return;
	const p = toScreen(e);
	if (Math.hypot(p.x - downPos.x, p.y - downPos.y) > 15) {
		moved = true;
		clearTimeout(holdTimer);
	}
});

canvas.addEventListener('mouseup', e => {
	clearTimeout(holdTimer);
	canvas.style.cursor = HAND_CURSOR;
	if (!downPos || e.button !== 0) return;
	const up = toScreen(e);
	const dist = Math.hypot(up.x - downPos.x, up.y - downPos.y);
	if (holdSent) {
		downPos = null;
		return;
	}
	if (dist > 30) {
		const duration = Math.max(60, Math.min(600, Date.now() - downTime));
		send({ type: 'swipe', x1: downPos.x, y1: downPos.y, x2: up.x, y2: up.y, duration });
	} else {
		send({ type: 'tap', x: up.x, y: up.y });
	}
	downPos = null;
});

canvas.addEventListener('mouseleave', () => {
	clearTimeout(holdTimer);
	canvas.style.cursor = HAND_CURSOR;
	downPos = null;
});

canvas.addEventListener('contextmenu', e => {
	e.preventDefault();
	send({ type: 'back' });
});

canvas.addEventListener('wheel', e => {
	e.preventDefault();
	const p = toScreen(e);
	send({ type: 'wheel', x: p.x, y: p.y, dx: Math.sign(e.deltaX) * 100, dy: Math.sign(e.deltaY) * 100 });
}, { passive: false });

function makeDraggable(el, onClick) {
	let dragging = false;
	let moved = false;
	let sx = 0;
	let sy = 0;
	let ox = 0;
	let oy = 0;
	el.addEventListener('mousedown', e => {
		dragging = true;
		moved = false;
		sx = e.clientX;
		sy = e.clientY;
		const rect = el.getBoundingClientRect();
		const stageRect = stage.getBoundingClientRect();
		ox = rect.left - stageRect.left;
		oy = rect.top - stageRect.top;
		e.preventDefault();
	});
	window.addEventListener('mousemove', e => {
		if (!dragging) return;
		const dx = e.clientX - sx;
		const dy = e.clientY - sy;
		if (Math.hypot(dx, dy) > 5) moved = true;
		if (moved) {
			el.style.left = (ox + dx) + 'px';
			el.style.top = (oy + dy) + 'px';
			el.style.right = 'auto';
			el.style.bottom = 'auto';
		}
	});
	window.addEventListener('mouseup', () => {
		if (!dragging) return;
		dragging = false;
		if (!moved) onClick();
	});
}
makeDraggable(document.getElementById('fabBack'), () => send({ type: 'back' }));
makeDraggable(document.getElementById('fabHome'), () => send({ type: 'home' }));
document.getElementById('recents').addEventListener('click', () => send({ type: 'recents' }));
function showRemoteOptions(expanded) {
	remoteOptions.hidden = !expanded;
	optionsToggle.setAttribute('aria-expanded', String(expanded));
}

optionsToggle.addEventListener('click', () => showRemoteOptions(remoteOptions.hidden));
lockBtn.addEventListener('click', () => {
	if (!controlReady()) {
		setStatus('请连接手机后再锁屏');
		return;
	}
	const request = randomBytes(8).toString('hex');
	const socket = controlSocket;
	const replies = createInterface({ input: socket, crlfDelay: Infinity });
	const timeout = setTimeout(() => finish('手机未确认锁屏，请检查手机端版本和连接'), 3000);
	function finish(message) {
		if (cancelLockRequest !== finish) return;
		cancelLockRequest = null;
		clearTimeout(timeout);
		replies.close();
		socket.resume();
		lockBtn.disabled = false;
		if (message) setStatus(message);
	}
	cancelLockRequest = finish;
	lockBtn.disabled = true;
	const onConnectionLost = () => finish('连接已断开，未收到锁屏确认');
	replies.once('error', onConnectionLost);
	replies.once('close', onConnectionLost);
	replies.on('line', line => {
		let reply;
		try { reply = JSON.parse(line); } catch { return; }
		if (reply?.type !== 'lock-result' || reply.request !== request) return;
		const messages = {
			locked: '手机已锁屏',
			unsupported: '锁屏功能需要 Android 9 或更新版本',
			accessibility: '请启用手机端的「企业微信定时器」无障碍服务',
			failed: '手机未能锁屏，请检查系统设置'
		};
		finish(Object.hasOwn(messages, reply.status) ? messages[reply.status] : '手机未确认锁屏');
	});
	setStatus('正在锁屏…');
	send({ type: 'lock', request });
});
unlockBtn.addEventListener('click', async () => {
	cancelLockRequest?.();
	if (send({ type: 'unlock' })) {
		setStatus('已请求解锁手机');
		return;
	}
	if (pairingAttempt || usbAttempt) {
		setStatus('正在连接手机，请稍候');
		return;
	}
	unlockBtn.disabled = true;
	setStatus('正在唤醒并连接手机…');
	try {
		const wakeRequested = await usbAction('USB_WAKE').then(() => true, () => false);
		if (!await connectUsb()) {
			showRemoteOptions(true);
			return;
		}
		const socket = controlSocket;
		for (let attempt = 0; attempt < 12 && socket && socket === controlSocket && !socket.destroyed; attempt++) {
			if (send({ type: 'unlock' })) {
				setStatus('已请求解锁手机');
				return;
			}
			await new Promise(resolve => setTimeout(resolve, 120));
		}
		setStatus(wakeRequested ? '已请求亮屏，未接通解锁通道' : '未接通手机的解锁通道');
	} finally {
		unlockBtn.disabled = false;
	}
});
usbBtn.addEventListener('click', connectUsb);

function describeProjectionState(state) {
	switch (state) {
		case 'locked': return '手机仍在锁屏或息屏。请先唤醒并解锁，再恢复投屏。';
		case 'accessibility': return '请在手机上启用「企业微信定时器」无障碍服务。';
		case 'other-request': return '手机上已有另一个录屏请求，请先处理该请求。';
		default: return '未找到可确认的投屏请求。请重试，或在手机上确认系统授权。';
	}
}

function showProjectionStatus(message) {
	projectionStatus.textContent = message;
}

async function waitForProjection(request, expected) {
	for (let attempt = 0; attempt < 8 && projectionRequest === request; attempt++) {
		const state = await usbAction('USB_PROJECTION_STATUS', request);
		if (expected.includes(state) || ['locked', 'accessibility', 'other-request'].includes(state)) return state;
		await new Promise(resolve => setTimeout(resolve, 600));
	}
	return 'missing';
}

async function finishProjection(request) {
	if (projectionRequest !== request) return;
	projectionRequest = null;
	projectionDialog.close();
	if (!controlReady()) await connectUsb();
}

document.getElementById('restoreProjection').addEventListener('click', async () => {
	const request = randomBytes(16).toString('hex');
	projectionRequest = request;
	projectionConfirm.disabled = true;
	showProjectionStatus('正在检查手机投屏状态…');
	projectionDialog.showModal();
	try {
		const current = await usbAction('USB_PROJECTION_STATUS', request);
		if (projectionRequest !== request) return;
		if (current === 'active') {
			await finishProjection(request);
			return;
		}
		if (current !== 'missing') {
			showProjectionStatus(describeProjectionState(current));
			return;
		}
		await requestProjection(request);
		if (projectionRequest !== request) {
			await usbAction('USB_PROJECTION_CANCEL', request);
			return;
		}
		const state = await waitForProjection(request, ['ready', 'active']);
		if (projectionRequest !== request) return;
		if (state === 'active') {
			await finishProjection(request);
			return;
		}
		if (state !== 'ready') {
			showProjectionStatus(describeProjectionState(state));
			return;
		}
		showProjectionStatus('手机上的「企业微信定时器」请求分享整个屏幕。确认后，手机画面会显示在此电脑。');
		projectionConfirm.disabled = false;
	} catch (error) {
		if (projectionRequest === request) showProjectionStatus(error.message);
	}
});

projectionConfirm.addEventListener('click', async () => {
	const request = projectionRequest;
	if (!request || projectionConfirm.disabled) return;
	projectionConfirm.disabled = true;
	projectionCancel.disabled = true;
	showProjectionStatus('正在确认手机的录屏请求…');
	try {
		const result = await usbAction('USB_PROJECTION_CONFIRM', request);
		const state = result === 'confirming' ? await waitForProjection(request, ['active']) : result;
		if (projectionRequest !== request) return;
		if (state === 'active') await finishProjection(request);
		else showProjectionStatus(describeProjectionState(state));
	} catch (error) {
		if (projectionRequest === request) showProjectionStatus(error.message);
	} finally {
		projectionCancel.disabled = false;
	}
});

projectionCancel.addEventListener('click', () => projectionDialog.close());
projectionDialog.addEventListener('cancel', event => {
	if (projectionCancel.disabled) event.preventDefault();
});
projectionDialog.addEventListener('close', () => {
	const request = projectionRequest;
	projectionRequest = null;
	if (request) usbAction('USB_PROJECTION_CANCEL', request).catch(() => {});
});

const letterRows = ['1234567890', 'qwertyuiop', 'asdfghjkl', 'zxcvbnm'];
const symbolRows = ['!@#$%^&*()', '-_+=[]{}<>', '.:,;?/\\|~`', '，。？！、：；'];
const keyboardKeys = document.getElementById('virtualKeys');
const keyboardCase = document.getElementById('keyboardCase');
const keyboardSymbols = document.getElementById('keyboardSymbols');
const keyboardMessage = document.getElementById('keyboardMessage');

function renderVirtualKeys() {
	const symbols = keyboardSymbols.getAttribute('aria-pressed') === 'true';
	const uppercase = keyboardCase.getAttribute('aria-pressed') === 'true';
	const rows = (symbols ? symbolRows : letterRows).map(characters => {
		const row = document.createElement('div');
		row.className = 'keyboard-row';
		for (const character of uppercase ? characters.toUpperCase() : characters) {
			const key = document.createElement('button');
			key.type = 'button';
			key.dataset.text = character;
			key.textContent = character;
			row.append(key);
		}
		return row;
	});
	keyboardCase.disabled = symbols;
	keyboardKeys.replaceChildren(...rows);
}

keyboardButton.addEventListener('click', () => {
	keyboardPanel.hidden = !keyboardPanel.hidden;
	keyboardButton.setAttribute('aria-expanded', String(!keyboardPanel.hidden));
	keyboardMessage.textContent = '';
});

physicalKeyboard.addEventListener('click', () => {
	const enabled = physicalKeyboard.getAttribute('aria-pressed') !== 'true';
	physicalKeyboard.setAttribute('aria-pressed', String(enabled));
	if (!enabled) keyboardInput.blur();
});

for (const toggle of [keyboardCase, keyboardSymbols]) {
	toggle.addEventListener('click', () => {
		toggle.setAttribute('aria-pressed', String(toggle.getAttribute('aria-pressed') !== 'true'));
		renderVirtualKeys();
	});
}
renderVirtualKeys();

function sendVirtualKey(command) {
	const sent = send(command);
	keyboardMessage.textContent = sent ? '' : '请先在「连接与控制」里连接手机。';
	return sent;
}

keyboardPanel.addEventListener('click', event => {
	const key = event.target.closest('button');
	if (key?.dataset.text !== undefined) {
		sendVirtualKey({ type: 'type', text: key.dataset.text });
	} else if (key?.dataset.direct === 'space') {
		sendVirtualKey({ type: 'type', text: ' ' });
	} else if (key?.dataset.direct) {
		sendVirtualKey({ type: 'key', key: key.dataset.direct });
	}
});

document.getElementById('keyboardPaste').addEventListener('click', () => {
	const text = clipboard.readText();
	if (text) {
		keyboardDraft.setRangeText(text, keyboardDraft.selectionStart, keyboardDraft.selectionEnd, 'end');
		keyboardDraft.focus();
	}
	keyboardMessage.textContent = text ? '' : '剪贴板里没有文字。';
});

document.getElementById('keyboardSend').addEventListener('click', () => {
	if (!keyboardDraft.value) return;
	if (sendVirtualKey({ type: 'type', text: keyboardDraft.value })) {
		keyboardDraft.value = '';
		keyboardMessage.textContent = '文字已发送。';
	}
});

function sendKeyboardText() {
	const value = keyboardInput.value;
	keyboardInput.value = '';
	if (value) send({ type: 'type', text: value });
}

keyboardInput.addEventListener('compositionstart', () => { composing = true; });
keyboardInput.addEventListener('compositionend', e => {
	composing = false;
	if (!e.data) keyboardInput.value = '';
	setTimeout(() => {
		if (!composing) sendKeyboardText();
	}, 0);
});
keyboardInput.addEventListener('input', e => {
	if (!composing && !e.isComposing) sendKeyboardText();
});

keyboardInput.addEventListener('keydown', e => {
	if (composing || e.isComposing) return;
	if (e.key === 'Backspace' || e.key === 'Enter') {
		e.preventDefault();
		sendKeyboardText();
		send({ type: 'key', key: e.key.toLowerCase() });
	}
});

window.addEventListener('keydown', e => {
	if (e.key === 'Escape' && !projectionDialog.open && !composing && !e.isComposing && !document.getElementById('lanControls').contains(e.target) && !keyboardPanel.contains(e.target)) {
		send({ type: 'back' });
	}
});

connectBtn.addEventListener('click', connectLan);
disconnectBtn.addEventListener('click', () => disconnect());
discoverButton.addEventListener('click', findPhones);
devices.addEventListener('change', () => { ipInput.value = devices.value; });
ipInput.addEventListener('input', () => { devices.value = ipInput.value.trim(); });
pinInput.addEventListener('keydown', event => {
	if (event.key === 'Enter' && !connectBtn.disabled) connectLan();
});
findPhones();
