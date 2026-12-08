const net = require('net');
const ip = process.argv[2] || '127.0.0.1';
const socket = net.connect(8766, ip, () => {
	console.log('CONTROL_CONNECTED ' + ip + ':8766');
	socket.write(JSON.stringify({ type: 'wake' }) + '\n');
	console.log('sent wake');
	setTimeout(() => {
		socket.write(JSON.stringify({ type: 'unlock' }) + '\n');
		console.log('sent unlock');
	}, 1500);
	setTimeout(() => { socket.destroy(); process.exit(0); }, 7000);
});
socket.on('error', e => { console.log('CONTROL_ERROR ' + e.message); process.exit(1); });
