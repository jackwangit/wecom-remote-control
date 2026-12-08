const net = require('net');
const host = process.argv[2] || '127.0.0.1';
const socket = net.connect(8765, host, () => console.log('connected'));
let buffer = Buffer.alloc(0);
let frames = 0;
let bytes = 0;
socket.on('data', chunk => {
	buffer = Buffer.concat([buffer, chunk]);
	while (buffer.length >= 4) {
		const len = buffer.readUInt32BE(0);
		if (buffer.length < 4 + len) break;
		const message = buffer.subarray(4, 4 + len);
		buffer = buffer.subarray(4 + len);
		const type = message[0];
		const payload = message.subarray(1);
		if (type === 0) {
			const cfg = JSON.parse(payload.toString());
			console.log('CONFIG', JSON.stringify({
				w: cfg.width, h: cfg.height, sw: cfg.screenWidth, sh: cfg.screenHeight,
				spsLen: Buffer.from(cfg.sps, 'base64').length,
				ppsLen: Buffer.from(cfg.pps, 'base64').length,
				spsHex: Buffer.from(cfg.sps, 'base64').subarray(0, 8).toString('hex')
			}));
		} else {
			frames++; bytes += payload.length;
			if (frames <= 3) console.log('FRAME', frames, 'len', payload.length, 'head', payload.subarray(0, 8).toString('hex'));
		}
	}
});
socket.on('error', e => console.log('ERR', e.message));
setTimeout(() => { console.log('TOTAL frames', frames, 'bytes', bytes); socket.destroy(); process.exit(0); }, 3000);
