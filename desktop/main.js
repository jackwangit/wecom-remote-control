const { app, BrowserWindow } = require('electron');

function createWindow() {
	const win = new BrowserWindow({
		width: 460,
		height: 940,
		title: 'WeCom 远程投屏',
		webPreferences: {
			nodeIntegration: true,
			contextIsolation: false
		}
	});
	win.setMenuBarVisibility(false);
	win.webContents.on('console-message', (event, level, message) => console.log('[renderer]', message));
	win.loadFile('index.html');
}

app.whenReady().then(createWindow);
app.on('window-all-closed', () => app.quit());