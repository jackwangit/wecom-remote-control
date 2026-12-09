package com.androidyc.wecomtimer;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.app.KeyguardManager;
import android.content.Context;
import android.content.Intent;
import android.graphics.Path;
import android.graphics.Rect;
import android.icu.text.BreakIterator;
import android.os.Build;
import android.os.Bundle;
import android.os.PowerManager;
import android.util.DisplayMetrics;
import android.util.Log;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;

import java.util.Random;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

public class LaunchService extends AccessibilityService {
	private static final String ICON = "企业微信";
	private static final int MAX_PAGES = 5;
	private static volatile LaunchService connected;

	private final ExecutorService worker = Executors.newSingleThreadExecutor();
	private final AtomicBoolean running = new AtomicBoolean(false);
	private final Random random = new Random();

	static boolean available() {
		return connected != null;
	}

	static String openWeCom() {
		LaunchService service = connected;
		return service == null ? "无障碍服务未连接，已跳过" : service.startHumanOpen();
	}

	static boolean remoteTap(float x, float y) {
		LaunchService service = connected;
		if (service == null) {
			return false;
		}
		Path path = new Path();
		path.moveTo(x, y);
		GestureDescription gesture = new GestureDescription.Builder()
			.addStroke(new GestureDescription.StrokeDescription(path, 0, 80)).build();
		return service.dispatchGesture(gesture, null, null);
	}

	static boolean remoteSwipe(float x1, float y1, float x2, float y2, long duration) {
		LaunchService service = connected;
		if (service == null) {
			return false;
		}
		Path path = new Path();
		path.moveTo(x1, y1);
		path.lineTo(x2, y2);
		GestureDescription gesture = new GestureDescription.Builder()
			.addStroke(new GestureDescription.StrokeDescription(path, 0, Math.max(1, duration))).build();
		return service.dispatchGesture(gesture, null, null);
	}

	static boolean remoteHold(float x, float y, long duration) {
		LaunchService service = connected;
		if (service == null) {
			return false;
		}
		Path path = new Path();
		path.moveTo(x, y);
		GestureDescription gesture = new GestureDescription.Builder()
			.addStroke(new GestureDescription.StrokeDescription(path, 0, Math.max(1, duration))).build();
		return service.dispatchGesture(gesture, null, null);
	}

	static boolean remoteGlobalAction(int action) {
		LaunchService service = connected;
		return service != null && service.performGlobalAction(action);
	}

	static void trace(android.content.Context context, String message) {
		Log.i(TaskScheduler.LOG_TAG, message);
		try {
			java.io.File dir = context.getExternalFilesDir(null);
			if (dir == null) {
				dir = context.getFilesDir();
			}
			if (!dir.exists()) {
				dir.mkdirs();
			}
			java.io.File file = new java.io.File(dir, "trace.log");
			if (file.length() > 500_000) {
				file.delete();
			}
			java.io.FileOutputStream out = new java.io.FileOutputStream(file, true);
			String line = android.text.format.DateFormat.format("MM-dd kk:mm:ss", System.currentTimeMillis()) + " " + message + "\n";
			out.write(line.getBytes("UTF-8"));
			out.flush();
			out.close();
		} catch (Exception error) {
			Log.w(TaskScheduler.LOG_TAG, "trace write failed", error);
		}
	}

	static void remoteWheel(float x, float y, int dx, int dy) {
		LaunchService service = connected;
		if (service == null) {
			return;
		}
		AccessibilityNodeInfo root = service.getRootInActiveWindow();
		boolean vertical = findVerticalScroll(root);
		if (root != null) {
			root.recycle();
		}
		int delta = dy != 0 ? dy : dx;
		if (delta == 0) {
			return;
		}
		int dir = delta > 0 ? 1 : -1;
		if (vertical) {
			remoteSwipe(x, y + dir * 250, x, y - dir * 250, 250);
		} else {
			remoteSwipe(x + dir * 300, y, x - dir * 300, y, 300);
		}
	}

	private static boolean findVerticalScroll(AccessibilityNodeInfo node) {
		if (node == null) {
			return false;
		}
		if (node.isScrollable()) {
			String cls = String.valueOf(node.getClassName());
			if (!cls.contains("ViewPager") && !cls.contains("HorizontalScrollView")) {
				return true;
			}
		}
		for (int index = 0; index < node.getChildCount(); index++) {
			if (findVerticalScroll(node.getChild(index))) {
				return true;
			}
		}
		return false;
	}

	static void remoteType(String text) {
		if (text == null || text.isEmpty()) {
			return;
		}
		AccessibilityNodeInfo field = findRemoteInputField();
		if (field == null) {
			return;
		}
		try {
			editRemoteInput(field, text, false);
		} finally {
			field.recycle();
		}
	}

	static void remoteKey(String key) {
		AccessibilityNodeInfo field = findRemoteInputField();
		if (field == null) {
			return;
		}
		try {
			if ("backspace".equals(key)) {
				editRemoteInput(field, "", true);
			} else if ("enter".equals(key)) {
				boolean handled = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R
					&& field.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.getId());
				if (!handled && field.isMultiLine()) {
					editRemoteInput(field, "\n", false);
				}
			}
		} finally {
			field.recycle();
		}
	}

	private static AccessibilityNodeInfo findRemoteInputField() {
		LaunchService service = connected;
		if (service == null || service.getSystemService(KeyguardManager.class).isKeyguardLocked()) {
			return null;
		}
		AccessibilityNodeInfo field = service.findFocus(AccessibilityNodeInfo.FOCUS_INPUT);
		if (field == null || (field.isEditable() && field.isEnabled() && !field.isPassword())) {
			return field;
		}
		field.recycle();
		return null;
	}

	private static void editRemoteInput(AccessibilityNodeInfo field, String replacement, boolean backspace) {
		CharSequence current = field.getText();
		String value = current == null || field.isShowingHintText() ? "" : current.toString();
		int start = field.getTextSelectionStart();
		int end = field.getTextSelectionEnd();
		if (start < 0 || end < 0 || start > value.length() || end > value.length()) {
			start = value.length();
			end = start;
		} else if (start > end) {
			int previousStart = start;
			start = end;
			end = previousStart;
		}
		if (backspace && start == end) {
			if (start == 0) {
				return;
			}
			BreakIterator characters = BreakIterator.getCharacterInstance();
			characters.setText(value);
			start = characters.preceding(start);
		}
		String updated = value.substring(0, start) + replacement + value.substring(end);
		Bundle text = new Bundle();
		text.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, updated);
		if (field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, text)) {
			int cursor = start + replacement.length();
			Bundle selection = new Bundle();
			selection.putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, cursor);
			selection.putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, cursor);
			field.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, selection);
		}
	}

	static void remoteWake() {
		LaunchService service = connected;
		Log.i(TaskScheduler.LOG_TAG, "remoteWake connected=" + (service != null));
		if (service == null) {
			return;
		}
		new Thread(() -> {
			try {
				service.wakeScreen();
			} catch (InterruptedException error) {
				Thread.currentThread().interrupt();
			}
		}, "rc-wake").start();
	}

	static boolean projectionPrompt(String packageName, String appLabel, boolean confirm) {
		LaunchService service = connected;
		if (service == null) return false;
		AccessibilityNodeInfo root = service.getRootInActiveWindow();
		if (root == null) return false;
		try {
			if (!packageName.equals(String.valueOf(root.getPackageName()))) return false;
			var labels = root.findAccessibilityNodeInfosByText(appLabel);
			for (AccessibilityNodeInfo label : labels) label.recycle();
			if (labels.isEmpty()) return false;
			var buttons = root.findAccessibilityNodeInfosByViewId("android:id/button1");
			try {
				for (AccessibilityNodeInfo button : buttons) {
					boolean positive = switch (String.valueOf(button.getText())) {
						case "立即开始", "开始录制", "开始投屏", "共享屏幕", "共享", "Start now", "Start recording", "Share screen", "Share" -> true;
						default -> false;
					};
					if (positive && button.isEnabled() && button.isClickable() && button.isVisibleToUser()) {
						return !confirm || button.performAction(AccessibilityNodeInfo.ACTION_CLICK);
					}
				}
				return false;
			} finally {
				for (AccessibilityNodeInfo button : buttons) button.recycle();
			}
		} finally {
			root.recycle();
		}
	}

	static void remoteUnlock() {
		LaunchService service = connected;
		if (service == null) {
			return;
		}
		new Thread(() -> {
			try {
				service.wakeScreen();
				service.ensureUnlocked();
			} catch (InterruptedException error) {
				Thread.currentThread().interrupt();
			}
		}, "rc-unlock").start();
	}

	private String startHumanOpen() {
		if (!running.compareAndSet(false, true)) {
			return "上一次打开仍在进行，请稍候";
		}
		worker.execute(() -> {
			String result;
			try {
				result = humanOpen();
			} catch (InterruptedException error) {
				Thread.currentThread().interrupt();
				result = "模拟打开被中断";
			} catch (RuntimeException error) {
				Log.w(TaskScheduler.LOG_TAG, "Human open failed", error);
				result = "模拟打开失败，已直接打开：" + WeCom.open(this);
			} finally {
				running.set(false);
			}
			new TaskStore(this).recordResult(System.currentTimeMillis(), result);
		});
		return "正在唤醒并解锁，模拟点击打开企业微信…";
	}

	/** 唤醒 → 解锁 → 回桌面 → 定位企业微信图标 → 移入屏幕后拟真点击；移不进来则直接点击图标节点。 */
	private String humanOpen() throws InterruptedException {
		trace(this, "humanOpen start");
		wakeScreen();
		String unlockError = ensureUnlocked();
		trace(this, "unlock result=" + unlockError);
		if (unlockError != null) {
			return unlockError;
		}
		performGlobalAction(GLOBAL_ACTION_HOME);
		TimeUnit.MILLISECONDS.sleep(1000);
		DisplayMetrics metrics = getResources().getDisplayMetrics();
		for (int attempt = 0; attempt < 3; attempt++) {
			AccessibilityNodeInfo root = getRootInActiveWindow();
			if (root != null && String.valueOf(root.getPackageName()).contains("com.tencent.wework")) {
				root.recycle();
				return "已打开企业微信";
			}
			AccessibilityNodeInfo node = findRaw(root);
			if (node != null) {
				Rect bounds = new Rect();
				node.getBoundsInScreen(bounds);
				if (onScreen(bounds, metrics)) {
					Rect target = tapBounds(node, metrics);
					trace(this, "tap target b=" + target.toShortString());
					node.recycle();
					if (root != null) {
						root.recycle();
					}
					tap(target);
					if (waitWeComForeground(2000)) {
						return "已模拟点击打开企业微信";
					}
					trace(this, "tap did not open, try icon click");
				} else {
					trace(this, "icon offscreen b=" + bounds.toShortString() + ", click directly");
					node.recycle();
					if (root != null) {
						root.recycle();
					}
				}
				String clicked = clickIconNode();
				trace(this, "icon click result=" + clicked);
				if (clicked != null) {
					return clicked;
				}
			} else if (root != null) {
				root.recycle();
			}
			TimeUnit.MILLISECONDS.sleep(600);
		}
		trace(this, "fallback direct launch");
		return "桌面未找到图标，" + WeCom.open(this);
	}

	private String clickIconNode() throws InterruptedException {
		AccessibilityNodeInfo root = getRootInActiveWindow();
		if (root == null) {
			return null;
		}
		String pkg = String.valueOf(root.getPackageName());
		if (pkg.contains("com.tencent.wework")) {
			root.recycle();
			return "已打开企业微信";
		}
		if (!pkg.contains("home") && !pkg.contains("launcher")) {
			root.recycle();
			return null;
		}
		AccessibilityNodeInfo node = findRaw(root);
		if (node != null) {
			AccessibilityNodeInfo click = clickableAncestor(node);
			boolean ok = click != null && click.performAction(AccessibilityNodeInfo.ACTION_CLICK);
			trace(this, "icon click ok=" + ok + " pkg=" + pkg);
			if (click != null) {
				click.recycle();
			}
			node.recycle();
			root.recycle();
			boolean foreground = ok && waitWeComForeground(5000);
			trace(this, "icon click foreground=" + foreground);
			if (foreground) {
				return "已点击桌面图标打开企业微信";
			}
		} else {
			trace(this, "icon click: node not found pkg=" + pkg);
			root.recycle();
		}
		return null;
	}

	private boolean waitWeComForeground(long timeout) throws InterruptedException {
		long deadline = System.currentTimeMillis() + timeout;
		while (System.currentTimeMillis() < deadline) {
			AccessibilityNodeInfo root = getRootInActiveWindow();
			if (root != null) {
				CharSequence pkg = root.getPackageName();
				boolean foreground = pkg != null && pkg.toString().contains("com.tencent.wework");
				root.recycle();
				if (foreground) {
					return true;
				}
			}
			TimeUnit.MILLISECONDS.sleep(200);
		}
		return false;
	}

	// ---------- 唤醒与解锁 ----------

	@SuppressWarnings("deprecation")
	static void wakeDisplay(Context context) {
		PowerManager power = context.getSystemService(PowerManager.class);
		PowerManager.WakeLock lock = power.newWakeLock(
			PowerManager.SCREEN_BRIGHT_WAKE_LOCK | PowerManager.ACQUIRE_CAUSES_WAKEUP, "WeComTimer:wake");
		lock.acquire(12000);
	}

	private void wakeScreen() throws InterruptedException {
		PowerManager power = getSystemService(PowerManager.class);
		Log.i(TaskScheduler.LOG_TAG, "wakeScreen before interactive=" + power.isInteractive());
		wakeDisplay(this);
		TimeUnit.MILLISECONDS.sleep(700);
		Log.i(TaskScheduler.LOG_TAG, "wakeScreen after interactive=" + power.isInteractive());
	}

	private String ensureUnlocked() throws InterruptedException {
		KeyguardManager keyguard = getSystemService(KeyguardManager.class);
		if (!keyguard.isKeyguardLocked()) {
			return null;
		}
		String password = new TaskStore(this).unlockPassword();
		if (password.isEmpty()) {
			return "手机已锁屏，但未设置解锁密码，已跳过";
		}
		for (int attempt = 0; attempt < 2; attempt++) {
			swipeUp();
			TimeUnit.MILLISECONDS.sleep(800);
			enterPassword(password);
			long deadline = System.currentTimeMillis() + 3500;
			while (System.currentTimeMillis() < deadline) {
				if (!keyguard.isKeyguardLocked()) {
					return null;
				}
				TimeUnit.MILLISECONDS.sleep(300);
			}
		}
		return "自动解锁失败，已跳过";
	}

	private void enterPassword(String password) throws InterruptedException {
		AccessibilityNodeInfo root = getRootInActiveWindow();
		AccessibilityNodeInfo field = findField(root);
		if (field != null) {
			field.performAction(AccessibilityNodeInfo.ACTION_FOCUS);
			field.performAction(AccessibilityNodeInfo.ACTION_CLICK);
			Bundle args = new Bundle();
			args.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, password);
			field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args);
			field.recycle();
			if (root != null) {
				root.recycle();
			}
			TimeUnit.MILLISECONDS.sleep(450);
			clickSubmit();
			return;
		}
		if (root != null) {
			root.recycle();
		}
		typeOnKeyboard(password);
	}

	private AccessibilityNodeInfo findField(AccessibilityNodeInfo node) {
		if (node == null) {
			return null;
		}
		CharSequence className = node.getClassName();
		boolean editable = node.isPassword()
			|| (className != null && className.toString().contains("EditText"));
		if (editable && node.isVisibleToUser()) {
			return node;
		}
		for (int index = 0; index < node.getChildCount(); index++) {
			AccessibilityNodeInfo child = node.getChild(index);
			AccessibilityNodeInfo found = findField(child);
			if (found != null) {
				return found;
			}
			if (child != null) {
				child.recycle();
			}
		}
		return null;
	}

	private void clickSubmit() throws InterruptedException {
		boolean clicked = false;
		for (AccessibilityWindowInfo window : getWindows()) {
			AccessibilityNodeInfo root = window.getRoot();
			if (root == null) {
				continue;
			}
			AccessibilityNodeInfo button = findSubmit(root);
			if (button != null) {
				Log.i(TaskScheduler.LOG_TAG, "submit found: text=" + button.getText()
					+ " desc=" + button.getContentDescription());
				boolean ok = button.performAction(AccessibilityNodeInfo.ACTION_CLICK);
				if (!ok) {
					Rect bounds = new Rect();
					button.getBoundsInScreen(bounds);
					tap(bounds);
				}
				button.recycle();
				clicked = true;
				root.recycle();
				break;
			}
			root.recycle();
		}
		Log.i(TaskScheduler.LOG_TAG, "clickSubmit clicked=" + clicked);
	}

	private AccessibilityNodeInfo findSubmit(AccessibilityNodeInfo node) {
		if (node == null) {
			return null;
		}
		if (node.isClickable() && isSubmit(node)) {
			return node;
		}
		for (int index = 0; index < node.getChildCount(); index++) {
			AccessibilityNodeInfo child = node.getChild(index);
			AccessibilityNodeInfo found = findSubmit(child);
			if (found != null) {
				return found;
			}
			if (child != null) {
				child.recycle();
			}
		}
		return null;
	}

	private boolean isSubmit(AccessibilityNodeInfo node) {
		String id = lower(node.getViewIdResourceName());
		return isEnterToken(lower(node.getText()).trim())
			|| isEnterToken(lower(node.getContentDescription()).trim())
			|| id.contains("enter");
	}

	private static boolean isEnterToken(String value) {
		switch (value) {
			case "确认":
			case "确定":
			case "完成":
			case "回车":
			case "前往":
			case "换行":
			case "解锁":
			case "进入":
			case "下一步":
			case "enter":
			case "done":
			case "go":
			case "next":
			case "send":
			case "unlock":
			case "→":
			case "✓":
				return true;
			default:
				return false;
		}
	}

	/** 兜底：直接点击软键盘上的按键逐字输入，再点回车。 */
	private void typeOnKeyboard(String password) throws InterruptedException {
		for (int index = 0; index < password.length(); index++) {
			String key = String.valueOf(password.charAt(index));
			AccessibilityNodeInfo root = getRootInActiveWindow();
			AccessibilityNodeInfo node = findKey(root, key);
			if (node != null) {
				node.performAction(AccessibilityNodeInfo.ACTION_CLICK);
				node.recycle();
			}
			if (root != null) {
				root.recycle();
			}
			TimeUnit.MILLISECONDS.sleep(120);
		}
		TimeUnit.MILLISECONDS.sleep(200);
		clickSubmit();
	}

	private AccessibilityNodeInfo findKey(AccessibilityNodeInfo node, String key) {
		if (node == null) {
			return null;
		}
		if (node.isClickable()
			&& (key.equalsIgnoreCase(lower(node.getText())) || key.equalsIgnoreCase(lower(node.getContentDescription())))) {
			return node;
		}
		for (int index = 0; index < node.getChildCount(); index++) {
			AccessibilityNodeInfo child = node.getChild(index);
			AccessibilityNodeInfo found = findKey(child, key);
			if (found != null) {
				return found;
			}
			if (child != null) {
				child.recycle();
			}
		}
		return null;
	}

	private static String lower(CharSequence value) {
		return value == null ? "" : value.toString().toLowerCase();
	}

	private void swipeUp() throws InterruptedException {
		DisplayMetrics metrics = getResources().getDisplayMetrics();
		float width = metrics.widthPixels;
		float height = metrics.heightPixels;
		float x = width * (0.45f + random.nextFloat() * 0.1f);
		float startY = height * 0.88f;
		float endY = height * 0.3f;
		long duration = 280 + random.nextInt(160);
		Path path = new Path();
		path.moveTo(x, startY);
		path.lineTo(x + (random.nextFloat() - 0.5f) * 20f, endY);
		dispatch(new GestureDescription.Builder()
			.addStroke(new GestureDescription.StrokeDescription(path, 0, duration)).build());
	}

	// ---------- 桌面查找与拟真点击 ----------

	private AccessibilityNodeInfo findRaw(AccessibilityNodeInfo node) {
		if (node == null) {
			return null;
		}
		if (contains(node.getText()) || contains(node.getContentDescription())) {
			return node;
		}
		for (int index = 0; index < node.getChildCount(); index++) {
			AccessibilityNodeInfo found = findRaw(node.getChild(index));
			if (found != null) {
				return found;
			}
		}
		return null;
	}

	private boolean contains(CharSequence value) {
		return value != null && value.toString().contains(ICON);
	}

	private boolean onScreen(Rect bounds, DisplayMetrics metrics) {
		return bounds.width() > 0 && bounds.height() > 0
			&& bounds.left >= 0 && bounds.top >= 0
			&& bounds.right <= metrics.widthPixels && bounds.bottom <= metrics.heightPixels;
	}

	private Rect tapBounds(AccessibilityNodeInfo node, DisplayMetrics metrics) {
		int maxWidth = (int) (metrics.widthPixels * 0.6f);
		int maxHeight = (int) (metrics.heightPixels * 0.6f);
		AccessibilityNodeInfo current = node;
		for (int depth = 0; current != null && depth < 5; depth++) {
			if (current.isClickable()) {
				Rect bounds = new Rect();
				current.getBoundsInScreen(bounds);
				if (bounds.width() > 0 && bounds.height() > 0 && bounds.width() <= maxWidth && bounds.height() <= maxHeight) {
					return bounds;
				}
			}
			current = current.getParent();
		}
		Rect bounds = new Rect();
		node.getBoundsInScreen(bounds);
		return bounds;
	}

	private AccessibilityNodeInfo clickableAncestor(AccessibilityNodeInfo node) {
		AccessibilityNodeInfo current = node;
		for (int depth = 0; current != null && depth < 5; depth++) {
			if (current.isClickable()) {
				return current;
			}
			current = current.getParent();
		}
		return node;
	}

	private boolean scrollForward(AccessibilityNodeInfo root) {
		AccessibilityNodeInfo scrollable = findScrollable(root);
		if (scrollable == null) {
			Log.i(TaskScheduler.LOG_TAG, "no scrollable node");
			return false;
		}
		boolean ok = scrollable.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD);
		Log.i(TaskScheduler.LOG_TAG, "scrollForward cls=" + scrollable.getClassName() + " ok=" + ok);
		scrollable.recycle();
		return ok;
	}

	private AccessibilityNodeInfo findScrollable(AccessibilityNodeInfo node) {
		if (node == null) {
			return null;
		}
		if (node.isScrollable()) {
			return node;
		}
		for (int index = 0; index < node.getChildCount(); index++) {
			AccessibilityNodeInfo found = findScrollable(node.getChild(index));
			if (found != null) {
				return found;
			}
		}
		return null;
	}

	private void tap(Rect bounds) throws InterruptedException {
		float x = bounds.centerX() + (random.nextFloat() - 0.5f) * bounds.width() * 0.4f;
		float y = bounds.centerY() + (random.nextFloat() - 0.5f) * bounds.height() * 0.4f;
		float driftX = (random.nextFloat() - 0.5f) * 6f;
		float driftY = (random.nextFloat() - 0.5f) * 6f;
		long duration = 70 + random.nextInt(70);
		Path path = new Path();
		path.moveTo(x, y);
		path.lineTo(x + driftX, y + driftY);
		dispatch(new GestureDescription.Builder()
			.addStroke(new GestureDescription.StrokeDescription(path, 0, duration)).build());
	}

	private void swipeLeft() throws InterruptedException {
		DisplayMetrics metrics = getResources().getDisplayMetrics();
		float width = metrics.widthPixels;
		float height = metrics.heightPixels;
		float y = height * (0.45f + random.nextFloat() * 0.1f);
		float startX = width * (0.78f + random.nextFloat() * 0.08f);
		float endX = width * (0.18f + random.nextFloat() * 0.08f);
		float drift = (random.nextFloat() - 0.5f) * height * 0.03f;
		long duration = 260 + random.nextInt(180);
		Path path = new Path();
		path.moveTo(startX, y);
		path.quadTo((startX + endX) / 2f, y + drift, endX, y + drift * 0.5f);
		dispatch(new GestureDescription.Builder()
			.addStroke(new GestureDescription.StrokeDescription(path, 0, duration)).build());
	}

	private void dispatch(GestureDescription gesture) throws InterruptedException {
		CountDownLatch latch = new CountDownLatch(1);
		dispatchGesture(gesture, new GestureResultCallback() {
			@Override
			public void onCompleted(GestureDescription description) {
				Log.i(TaskScheduler.LOG_TAG, "gesture completed");
				latch.countDown();
			}

			@Override
			public void onCancelled(GestureDescription description) {
				Log.i(TaskScheduler.LOG_TAG, "gesture CANCELLED");
				latch.countDown();
			}
		}, null);
		latch.await(2500, TimeUnit.MILLISECONDS);
	}

	@Override
	protected void onServiceConnected() {
		connected = this;
		try {
			startForegroundService(new Intent(this, RemoteControlService.class));
		} catch (Exception error) {
			Log.w(TaskScheduler.LOG_TAG, "auto-start capture failed", error);
		}
	}

	@Override
	public boolean onUnbind(Intent intent) {
		if (connected == this) {
			connected = null;
		}
		return super.onUnbind(intent);
	}

	@Override
	public void onDestroy() {
		if (connected == this) {
			connected = null;
		}
		worker.shutdownNow();
		super.onDestroy();
	}

	@Override
	public void onAccessibilityEvent(AccessibilityEvent event) {
		// 通过主动读取当前窗口定位图标，不依赖事件回调。
	}

	@Override
	public void onInterrupt() {
	}
}
