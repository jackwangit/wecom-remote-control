package com.androidyc.wecomtimer;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.accessibilityservice.AccessibilityService;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Rect;
import android.hardware.display.VirtualDisplay;
import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaFormat;
import android.media.projection.MediaProjection;
import android.media.projection.MediaProjectionManager;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.provider.Settings;
import android.util.Base64;
import android.util.Log;
import android.view.Surface;
import android.view.WindowManager;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

public class RemoteControlService extends Service {
	static final String ACTION_START = "com.androidyc.wecomtimer.START_CAPTURE";
	static final String ACTION_STOP = "com.androidyc.wecomtimer.STOP_CAPTURE";
	static final int VIDEO_PORT = 8765;
	static final int CONTROL_PORT = 8766;
	private static final String CHANNEL = "remote_control";
	private static final int NOTIFY_ID = 2;
	private static final String TAG = TaskScheduler.LOG_TAG;
	private static volatile boolean projecting;

	private MediaProjection projection;
	private MediaCodec encoder;
	private VirtualDisplay virtualDisplay;
	private Surface inputSurface;
	private volatile boolean running;
	private volatile byte[] videoConfig;
	private int videoWidth;
	private int videoHeight;
	private int screenWidth;
	private int screenHeight;

	private final List<VideoClient> videoClients = new CopyOnWriteArrayList<>();
	private final List<ServerSocket> usbServers = new ArrayList<>();
	private Thread encoderThread;
	private WifiManager.WifiLock wifiLock;
	private PowerManager.WakeLock cpuLock;
	private LanPairingSettings pairing;
	private LanRemoteServer lanServer;
	private final SharedPreferences.OnSharedPreferenceChangeListener pairingChanged = (preferences, key) -> {
		if (LanPairingSettings.CREDENTIALS.equals(key)) refreshLanServer();
	};

	static boolean isProjecting() {
		return projecting;
	}

	static void startProjection(Context context, int resultCode, Intent data) {
		context.startForegroundService(new Intent(context, RemoteControlService.class)
			.setAction(ACTION_START).putExtra("resultCode", resultCode).putExtra("data", data));
	}

	@Override
	public void onCreate() {
		super.onCreate();
		videoConfig = buildVideoConfig(false, null, null);
		pairing = new LanPairingSettings(this);
		pairing.preferences().registerOnSharedPreferenceChangeListener(pairingChanged);
	}

	@Override
	public int onStartCommand(Intent intent, int flags, int startId) {
		String action = intent == null ? null : intent.getAction();
		if (ACTION_STOP.equals(action)) {
			stopSelf();
			return START_NOT_STICKY;
		}
		startForeground(NOTIFY_ID, projectionNotification(virtualDisplay != null));
		acquireLocks();
		running = true;
		try {
			startServers();
		} catch (Exception error) {
			Log.w(TAG, "servers start", error);
		}
		if (intent != null && ACTION_START.equals(action) && intent.hasExtra("data") && projection == null) {
			int resultCode = intent.getIntExtra("resultCode", 0);
			Intent data = intent.getParcelableExtra("data");
			try {
				startCapture(resultCode, data);
				refreshLanServer();
				getSystemService(NotificationManager.class).notify(NOTIFY_ID, projectionNotification(true));
			} catch (Exception error) {
				Log.e(TAG, "startCapture failed", error);
				stopSelf();
				return START_NOT_STICKY;
			}
		}
		return START_STICKY;
	}

	private Notification projectionNotification(boolean capturing) {
		NotificationManager manager = getSystemService(NotificationManager.class);
		if (Build.VERSION.SDK_INT >= 26) {
			NotificationChannel channel = new NotificationChannel(CHANNEL, "远程投屏", NotificationManager.IMPORTANCE_LOW);
			manager.createNotificationChannel(channel);
		}
		PendingIntent openApp = PendingIntent.getActivity(this, 0,
			new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE);
		return new Notification.Builder(this, CHANNEL)
			.setContentTitle(capturing ? "远程投屏运行中" : "远程投屏等待授权")
			.setContentText(capturing ? "可通过 USB 或局域网配对连接" : "打开 App，点击远程投屏并确认授权")
			.setContentIntent(openApp)
			.setSmallIcon(R.drawable.ic_timer)
			.setOngoing(true)
			.build();
	}

	private void acquireLocks() {
		if (wifiLock == null) {
			WifiManager wifi = getSystemService(WifiManager.class);
			wifiLock = wifi.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "WeComTimer:wifi");
			wifiLock.setReferenceCounted(false);
		}
		if (!wifiLock.isHeld()) {
			wifiLock.acquire();
		}
		if (cpuLock == null) {
			PowerManager power = getSystemService(PowerManager.class);
			cpuLock = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "WeComTimer:cpu");
			cpuLock.setReferenceCounted(false);
		}
		if (!cpuLock.isHeld()) {
			cpuLock.acquire();
		}
	}

	private void startCapture(int resultCode, Intent data) throws Exception {
		MediaProjectionManager manager = getSystemService(MediaProjectionManager.class);
		projection = manager.getMediaProjection(resultCode, data);
		projection.registerCallback(new MediaProjection.Callback() {
			@Override
			public void onStop() {
				projecting = false;
				stopSelf();
			}
		}, new Handler(Looper.getMainLooper()));

		WindowManager windowManager = getSystemService(WindowManager.class);
		if (Build.VERSION.SDK_INT >= 30) {
			Rect bounds = windowManager.getMaximumWindowMetrics().getBounds();
			screenWidth = bounds.width();
			screenHeight = bounds.height();
		} else {
			screenWidth = getResources().getDisplayMetrics().widthPixels;
			screenHeight = getResources().getDisplayMetrics().heightPixels;
		}
		videoWidth = 540;
		videoHeight = Math.round(540f * screenHeight / screenWidth);
		if (videoHeight % 2 != 0) {
			videoHeight++;
		}
		int dpi = getResources().getDisplayMetrics().densityDpi;

		MediaFormat format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, videoWidth, videoHeight);
		format.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface);
		format.setInteger(MediaFormat.KEY_BIT_RATE, 4_000_000);
		format.setInteger(MediaFormat.KEY_FRAME_RATE, 30);
		format.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1);
		format.setInteger(MediaFormat.KEY_PREPEND_HEADER_TO_SYNC_FRAMES, 1);
		format.setInteger(MediaFormat.KEY_LATENCY, 1);
		format.setInteger(MediaFormat.KEY_PRIORITY, 0);
		encoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC);
		encoder.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
		inputSurface = encoder.createInputSurface();
		encoder.start();

		virtualDisplay = projection.createVirtualDisplay("remote-control",
			videoWidth, videoHeight, dpi, 0,
			inputSurface, null, null);
		projecting = true;

		videoConfig = buildVideoConfig(true, null, null);
		encoderThread = new Thread(this::drainEncoder, "rc-encoder");
		encoderThread.start();
		Log.i(TAG, "capture started " + videoWidth + "x" + videoHeight + " screen=" + screenWidth + "x" + screenHeight);
	}

	private void drainEncoder() {
		MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
		while (running) {
			int index;
			try {
				index = encoder.dequeueOutputBuffer(info, 10000);
			} catch (IllegalStateException error) {
				break;
			}
			if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
				MediaFormat format = encoder.getOutputFormat();
				videoConfig = buildVideoConfig(true, toBytes(format.getByteBuffer("csd-0")), toBytes(format.getByteBuffer("csd-1")));
				continue;
			}
			if (index < 0) {
				continue;
			}
			ByteBuffer buffer = encoder.getOutputBuffer(index);
			if (buffer != null && info.size > 0) {
				buffer.position(info.offset);
				buffer.limit(info.offset + info.size);
				byte[] frame = new byte[info.size];
				buffer.get(frame);
				broadcastVideo(frame);
			}
			encoder.releaseOutputBuffer(index, false);
		}
	}

	private static byte[] toBytes(ByteBuffer buffer) {
		if (buffer == null) {
			return new byte[0];
		}
		byte[] bytes = new byte[buffer.remaining()];
		buffer.get(bytes);
		return bytes;
	}

	private void startServers() throws Exception {
		if (!usbServers.isEmpty()) {
			return;
		}
		Exception lastError = null;
		for (String address : new String[]{"127.0.0.1", "::1"}) {
			try {
				startUsbListeners(InetAddress.getByName(address));
			} catch (Exception error) {
				lastError = error;
			}
		}
		if (usbServers.isEmpty() && lastError != null) throw lastError;
	}

	private void startUsbListeners(InetAddress loopback) throws Exception {
		ServerSocket videoServer = new ServerSocket(VIDEO_PORT, 16, loopback);
		ServerSocket controlServer;
		try {
			controlServer = new ServerSocket(CONTROL_PORT, 16, loopback);
		} catch (Exception error) {
			closeServer(videoServer);
			throw error;
		}
		usbServers.add(videoServer);
		usbServers.add(controlServer);
		new Thread(() -> acceptVideo(videoServer), "rc-video").start();
		new Thread(() -> acceptControl(controlServer), "rc-control").start();
		Log.i(TAG, "USB servers listening on " + loopback.getHostAddress());
	}

	private void refreshLanServer() {
		if (lanServer != null) {
			lanServer.close();
			lanServer = null;
		}
		if (!running || projection == null || encoderThread == null || !pairing.configured()) return;
		try {
			LanPairingSettings.Credentials credentials = pairing.load();
			if (credentials == null) return;
			String name = Settings.Global.getString(getContentResolver(), Settings.Global.DEVICE_NAME);
			if (name == null || name.trim().isEmpty()) name = Build.MODEL;
			name = name.substring(0, Math.min(60, name.length()));
			lanServer = new LanRemoteServer(credentials, name, this::handleLanChannel);
		} catch (Exception error) {
			Log.w(TAG, "LAN pairing unavailable", error);
		}
	}

	private void handleLanChannel(String channel, Socket socket, BufferedReader reader) throws Exception {
		if ("control".equals(channel)) {
			handleControlCommands(reader, socket.getOutputStream());
			return;
		}
		serveVideo(socket);
	}

	private void acceptVideo(ServerSocket videoServer) {
		while (running) {
			try {
				Socket socket = videoServer.accept();
				socket.setTcpNoDelay(true);
				socket.setKeepAlive(true);
				new Thread(() -> serveVideo(socket), "rc-video-client").start();
			} catch (Exception error) {
				if (running) {
					Log.w(TAG, "video accept error", error);
				}
				return;
			}
		}
	}

	private void serveVideo(Socket socket) {
		VideoClient client = new VideoClient(socket);
		try (socket) {
			client.sendConfig(videoConfig);
			videoClients.add(client);
			if (!running) return;
			Log.i(TAG, "video client connected");
			socket.getInputStream().read();
		} catch (Exception error) {
			if (running) Log.d(TAG, "video client disconnected: " + error.getMessage());
		} finally {
			videoClients.remove(client);
		}
	}

	private byte[] buildVideoConfig(boolean active, byte[] sps, byte[] pps) {
		try {
			JSONObject config = new JSONObject();
			config.put("type", "config");
			config.put("captureActive", active);
			config.put("width", videoWidth);
			config.put("height", videoHeight);
			config.put("screenWidth", screenWidth);
			config.put("screenHeight", screenHeight);
			config.put("sps", Base64.encodeToString(sps == null ? new byte[0] : sps, Base64.NO_WRAP));
			config.put("pps", Base64.encodeToString(pps == null ? new byte[0] : pps, Base64.NO_WRAP));
			return config.toString().getBytes(StandardCharsets.UTF_8);
		} catch (Exception error) {
			throw new IllegalStateException("Unable to encode video configuration", error);
		}
	}

	private void broadcastVideo(byte[] frame) {
		byte[] configuration = videoConfig;
		for (VideoClient client : videoClients) {
			try {
				client.sendFrame(configuration, frame);
			} catch (Exception error) {
				videoClients.remove(client);
				closeQuietly(client.socket);
			}
		}
	}

	private static final class VideoClient {
		private final Socket socket;
		private byte[] lastConfig;

		VideoClient(Socket socket) {
			this.socket = socket;
		}

		synchronized void sendConfig(byte[] config) throws Exception {
			if (lastConfig == config) return;
			writeMessage(socket.getOutputStream(), (byte) 0, config);
			lastConfig = config;
		}

		synchronized void sendFrame(byte[] config, byte[] frame) throws Exception {
			sendConfig(config);
			writeMessage(socket.getOutputStream(), (byte) 1, frame);
		}
	}

	private static void writeMessage(OutputStream out, byte type, byte[] payload) throws Exception {
		int length = payload.length + 1;
		out.write((length >>> 24) & 0xFF);
		out.write((length >>> 16) & 0xFF);
		out.write((length >>> 8) & 0xFF);
		out.write(length & 0xFF);
		out.write(type);
		out.write(payload);
		out.flush();
	}

	private void acceptControl(ServerSocket controlServer) {
		while (running) {
			try {
				Socket socket = controlServer.accept();
				socket.setTcpNoDelay(true);
				socket.setKeepAlive(true);
				new Thread(() -> handleControl(socket), "rc-control-client").start();
			} catch (Exception error) {
				if (running) {
					Log.w(TAG, "control accept error", error);
				}
				return;
			}
		}
	}

	private void handleControl(Socket socket) {
		try (BufferedReader reader = new BufferedReader(new InputStreamReader(socket.getInputStream(), "UTF-8"))) {
			handleControlCommands(reader, socket.getOutputStream());
		} catch (Exception error) {
			Log.w(TAG, "control client error", error);
		} finally {
			closeQuietly(socket);
		}
	}

	private void handleControlCommands(BufferedReader reader, OutputStream replies) throws Exception {
		String line;
		while (running && (line = reader.readLine()) != null) {
			JSONObject command = new JSONObject(line);
			String type = command.optString("type");
			Log.i(TAG, "control cmd type=" + type);
			if ("tap".equals(type)) {
				LaunchService.remoteTap((float) command.getDouble("x"), (float) command.getDouble("y"));
			} else if ("swipe".equals(type)) {
				LaunchService.remoteSwipe((float) command.getDouble("x1"), (float) command.getDouble("y1"),
					(float) command.getDouble("x2"), (float) command.getDouble("y2"), command.optLong("duration", 300));
			} else if ("hold".equals(type)) {
				LaunchService.remoteHold((float) command.getDouble("x"), (float) command.getDouble("y"), command.optLong("duration", 600));
			} else if ("back".equals(type)) {
				LaunchService.remoteGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK);
			} else if ("home".equals(type)) {
				LaunchService.remoteGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME);
			} else if ("recents".equals(type)) {
				LaunchService.remoteGlobalAction(AccessibilityService.GLOBAL_ACTION_RECENTS);
			} else if ("wake".equals(type)) {
				LaunchService.remoteWake();
			} else if ("lock".equals(type)) {
				String status;
				if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) {
					status = "unsupported";
				} else if (!LaunchService.available()) {
					status = "accessibility";
				} else {
					status = LaunchService.remoteGlobalAction(AccessibilityService.GLOBAL_ACTION_LOCK_SCREEN)
						? "locked" : "failed";
				}
				JSONObject result = new JSONObject().put("type", "lock-result")
					.put("request", command.optString("request")).put("status", status);
				replies.write((result + "\n").getBytes(StandardCharsets.UTF_8));
				replies.flush();
			} else if ("unlock".equals(type)) {
				LaunchService.remoteUnlock();
			} else if ("wheel".equals(type)) {
				LaunchService.remoteWheel((float) command.getDouble("x"), (float) command.getDouble("y"),
					command.optInt("dx", 0), command.optInt("dy", 0));
			} else if ("type".equals(type)) {
				LaunchService.remoteType(command.optString("text", ""));
			} else if ("key".equals(type)) {
				LaunchService.remoteKey(command.optString("key", ""));
			}
		}
	}

	private static void closeQuietly(Socket socket) {
		try {
			socket.close();
		} catch (Exception ignored) {
		}
	}

	@Override
	public void onDestroy() {
		running = false;
		projecting = false;
		pairing.preferences().unregisterOnSharedPreferenceChangeListener(pairingChanged);
		if (lanServer != null) lanServer.close();
		if (wifiLock != null && wifiLock.isHeld()) {
			wifiLock.release();
		}
		if (cpuLock != null && cpuLock.isHeld()) {
			cpuLock.release();
		}
		for (VideoClient client : videoClients) {
			closeQuietly(client.socket);
		}
		videoClients.clear();
		for (ServerSocket server : usbServers) closeServer(server);
		usbServers.clear();
		if (virtualDisplay != null) {
			virtualDisplay.release();
		}
		if (encoder != null) {
			try {
				encoder.stop();
			} catch (Exception ignored) {
			}
			encoder.release();
		}
		if (inputSurface != null) {
			inputSurface.release();
		}
		if (projection != null) {
			projection.stop();
		}
		stopForeground(true);
		super.onDestroy();
	}

	private static void closeServer(ServerSocket server) {
		try {
			if (server != null) {
				server.close();
			}
		} catch (Exception ignored) {
		}
	}

	@Override
	public IBinder onBind(Intent intent) {
		return null;
	}
}
