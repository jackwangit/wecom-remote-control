const dgram = require('node:dgram');
const tls = require('node:tls');
const { createHash, randomBytes } = require('node:crypto');
const { networkInterfaces } = require('node:os');
const { SRPClientSession, SRPParameters, SRPRoutines } = require('tssrp6a');

const PORT = 9876;
const IDENTITY = 'WeComRemote-LAN-v1';
const srp = new SRPRoutines(new SRPParameters(SRPParameters.PrimeGroup[2048], SRPParameters.H.SHA256));

function addressNumber(address) {
	return address.split('.').reduce((result, octet) => (result << 8) | Number(octet), 0);
}

function localBroadcasts() {
	const destinations = new Set();
	for (const addresses of Object.values(networkInterfaces())) {
		for (const { address, family, internal, netmask } of addresses) {
			if (family !== 'IPv4' || internal || netmask === '255.255.255.255') continue;
			const broadcast = addressNumber(address) | ~addressNumber(netmask);
			destinations.add([24, 16, 8, 0].map(shift => (broadcast >>> shift) & 255).join('.'));
		}
	}
	return destinations;
}

function discoverPhones() {
	return new Promise((resolve, reject) => {
		const destinations = localBroadcasts();
		if (!destinations.size) {
			resolve([]);
			return;
		}
		const socket = dgram.createSocket('udp4');
		const devices = new Map();
		const nonce = randomBytes(12).toString('hex');
		const query = Buffer.from('WECOM_DISCOVER_V1 ' + nonce);
		let retry;
		const timeout = setTimeout(() => finish(), 1600);
		function finish(error) {
			clearTimeout(timeout);
			clearTimeout(retry);
			try { socket.close(); } catch (ignored) { }
			if (error) reject(error);
			else resolve([...devices.values()]);
		}
		function broadcast() {
			for (const address of destinations) socket.send(query, PORT, address, () => {});
		}
		socket.once('error', finish);
		socket.on('message', (packet, sender) => {
			if (sender.port !== PORT || packet.length > 512) return;
			try {
				const response = JSON.parse(packet.toString('utf8'));
				if (response.type === 'wecom-remote-v1' && response.nonce === nonce && typeof response.name === 'string') {
					devices.set(sender.address, { address: sender.address, name: response.name.slice(0, 60) });
				}
			} catch (ignored) { }
		});
		socket.bind(0, () => {
			try {
				socket.setBroadcast(true);
				broadcast();
				retry = setTimeout(broadcast, 480);
			} catch (error) {
				finish(error);
			}
		});
	});
}

function waitForSocket(socket, event, consume) {
	return new Promise((resolve, reject) => {
		function closed() { failed(new Error('手机关闭了配对连接')); }
		function failed(error) { cleanup(); reject(error); }
		function receive(data) {
			try {
				const result = consume(data);
				if (result === undefined) return;
				cleanup();
				resolve(result);
			} catch (error) {
				failed(error);
			}
		}
		function cleanup() {
			socket.off('error', failed);
			socket.off('close', closed);
			socket.off(event, receive);
		}
		socket.once('error', failed);
		socket.once('close', closed);
		socket.on(event, receive);
	});
}

async function exchange(socket, request) {
	let pending = '';
	const reply = waitForSocket(socket, 'data', bytes => {
		pending += bytes.toString('utf8');
		if (pending.length > 1024) throw new Error('手机返回了无效配对信息');
		if (pending.endsWith('\n')) return JSON.parse(pending);
	});
	socket.write(JSON.stringify(request) + '\n');
	const response = await reply;
	if (response.error === 'invalid-pin') throw new Error('配对码错误');
	if (response.error === 'rate-limit') throw new Error('尝试次数过多，请稍后再试');
	return response;
}

function hexNumber(value, length) {
	if (typeof value !== 'string' || value.length > length || !/^[0-9a-f]+$/.test(value)) {
		throw new Error('手机返回了无效配对信息');
	}
	return BigInt('0x' + value);
}

async function pairChannel(host, pin, channel, signal, expectedFingerprint) {
	if (signal.aborted) throw signal.reason;
	// The certificate is authenticated by the fingerprint-bound SRP proof.
	const socket = tls.connect({ host, port: PORT, minVersion: 'TLSv1.2', rejectUnauthorized: false });
	const abort = () => socket.destroy();
	signal.addEventListener('abort', abort, { once: true });
	socket.on('error', () => {});
	const deadline = setTimeout(() => socket.destroy(new Error('局域网配对超时')), 6500);
	try {
		await waitForSocket(socket, 'secureConnect', () => true);
		const certificate = socket.getPeerCertificate().raw;
		if (!certificate) throw new Error('未收到手机证书');
		const fingerprint = createHash('sha256').update(certificate).digest('hex');
		if (expectedFingerprint && fingerprint !== expectedFingerprint) throw new Error('手机证书已变化，请重新连接');
		const challenge = await exchange(socket, { type: 'pair-v1', channel });
		const client = await new SRPClientSession(srp).step1(IDENTITY, fingerprint + ':' + pin);
		const proof = await client.step2(hexNumber(challenge.salt, 64), hexNumber(challenge.challenge, 512));
		if (socket.destroyed) throw new Error('手机关闭了配对连接');
		const response = await exchange(socket, { publicKey: proof.A.toString(16), proof: proof.M1.toString(16) });
		await proof.step3(hexNumber(response.proof, 64));
		if (socket.destroyed) throw new Error('手机关闭了配对连接');
		return { socket, fingerprint };
	} catch (error) {
		socket.destroy();
		throw error;
	} finally {
		clearTimeout(deadline);
		signal.removeEventListener('abort', abort);
	}
}

module.exports = { discoverPhones, pairChannel };
