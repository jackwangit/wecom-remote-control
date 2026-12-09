const { execFile } = require('node:child_process');
const { promisify } = require('node:util');

const run = promisify(execFile);
const appPackage = 'com.androidyc.wecomtimer';

async function adb(...args) {
	let stdout;
	try {
		({stdout} = await run('adb', ['-d', ...args], { windowsHide: true, timeout: 8000 }));
	} catch (error) {
		if (error.code === 'ENOENT') throw new Error('找不到 ADB，请检查 Android 平台工具');
		if (/unauthorized/.test(error.stderr || '')) throw new Error('请先在手机上允许 USB 调试');
		if (/more than one/.test(error.stderr || '')) throw new Error('请只连接需要操作的一部 USB 手机');
		throw new Error('USB 指令失败，请检查数据线和 USB 调试');
	}
	if (/^Error(?: type|:)/m.test(stdout)) throw new Error('手机端无法执行此操作，请检查 App 版本');
	return stdout;
}

async function usbAction(action, request) {
	const args = ['shell', 'am', 'broadcast', '-n', appPackage + '/.UsbProjectionReceiver', '-a', appPackage + '.' + action];
	if (request) args.push('--es', 'request', request);
	const output = await adb(...args);
	const result = output.match(/data="([a-z-]+)"/);
	if (!result) throw new Error('手机端未响应，请确认已安装支持 USB 恢复的新版');
	return result[1];
}

function requestProjection(request) {
	return adb('shell', 'am', 'start', '-W', '-n', appPackage + '/.UsbProjectionActivity', '--es', 'request', request);
}

module.exports = { adb, usbAction, requestProjection };
