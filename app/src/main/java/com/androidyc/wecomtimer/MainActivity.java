package com.androidyc.wecomtimer;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.media.projection.MediaProjectionManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.text.InputFilter;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsets;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

public class MainActivity extends Activity {
	static final DateTimeFormatter CLOCK = DateTimeFormatter.ofPattern("HH:mm", Locale.CHINA);
	private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("M月d日 EEEE", Locale.CHINA);
	private static final int GROUND = 0xFFF2F4F7;
	private static final int REQ_CAPTURE = 1001;
	private static final int INK = 0xFF141414;
	private static final int MUTED = 0xFF5E6269;
	private static final int BLUE = 0xFF1D5FBF;
	private static final int LINE = 0xFFE6E6E6;
	private final SharedPreferences.OnSharedPreferenceChangeListener changed = (preferences, key) -> render();
	private final Runnable refresh = this::render;
	private TaskScheduler scheduler;
	private LinearLayout page;

	@Override
	protected void onCreate(Bundle state) {
		super.onCreate(state);
		scheduler = new TaskScheduler(this);
		FrameLayout root = new FrameLayout(this);
		root.setBackgroundColor(GROUND);
		if (Build.VERSION.SDK_INT >= 30) {
			if (Build.VERSION.SDK_INT < 35) {
				getWindow().setDecorFitsSystemWindows(false);
			}
			root.setOnApplyWindowInsetsListener((view, insets) -> {
				var safe = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
				view.setPadding(safe.left, safe.top, safe.right, safe.bottom);
				return WindowInsets.CONSUMED;
			});
		}
		ScrollView scroll = new ScrollView(this);
		scroll.setFillViewport(true);
		root.addView(scroll, new FrameLayout.LayoutParams(-1, -1));
		FrameLayout canvas = new FrameLayout(this);
		scroll.addView(canvas, new ScrollView.LayoutParams(-1, -2));
		page = column();
		page.setPadding(dp(20), dp(22), dp(20), dp(28));
		int width = Math.min(getResources().getDisplayMetrics().widthPixels, dp(620));
		canvas.addView(page, new FrameLayout.LayoutParams(width, -2, Gravity.TOP | Gravity.CENTER_HORIZONTAL));
		setContentView(root);
		scheduler.store.preferences.registerOnSharedPreferenceChangeListener(changed);
		maybeAutoOpen();
	}

	@Override
	protected void onNewIntent(Intent intent) {
		super.onNewIntent(intent);
		setIntent(intent);
		maybeAutoOpen();
	}

	private void maybeAutoOpen() {
		if (getIntent().getBooleanExtra("auto_open", false)) {
			page.postDelayed(() -> {
				if (LaunchService.available()) {
					LaunchService.openWeCom();
				}
			}, 600);
		}
	}

	@Override
	protected void onResume() {
		super.onResume();
		scheduler.restoreIfMissing();
		render();
		page.postDelayed(refresh, 750);
	}

	@Override
	protected void onPause() {
		page.removeCallbacks(refresh);
		super.onPause();
	}

	@Override
	protected void onDestroy() {
		scheduler.store.preferences.unregisterOnSharedPreferenceChangeListener(changed);
		super.onDestroy();
	}

	private void render() {
		List<Task> tasks = scheduler.store.read();
		tasks.sort(Comparator.<Task>comparingLong(task -> task.nextAt() == 0 ? Long.MAX_VALUE : task.nextAt())
			.thenComparing(Task::start));
		long earliest = TaskScheduler.earliest(tasks);
		boolean installed = WeCom.available(this);
		boolean exact = scheduler.allowed();
		boolean connected = LaunchService.available();
		page.removeAllViews();

		LinearLayout header = row();
		ImageView mark = new ImageView(this);
		mark.setImageResource(R.drawable.ic_timer);
		LinearLayout.LayoutParams markPosition = new LinearLayout.LayoutParams(dp(30), dp(30));
		markPosition.rightMargin = dp(10);
		header.addView(mark, markPosition);
		header.addView(text(getString(R.string.app_name), 24, INK, true));
		add(page, header, 0);

		LinearLayout next = panel();
		next.addView(text("下次打开", 14, MUTED, true));
		String nextTime = earliest > 0 ? format(earliest, CLOCK) : "—";
		TextView figure = text(nextTime, 36, earliest > 0 ? BLUE : MUTED, false);
		figure.setFontFeatureSettings("tnum");
		add(next, figure, 3);
		String caption = earliest == 0 ? "暂无已启用的任务" : format(earliest, DAY);
		if (earliest > 0 && (!exact || !connected || !installed)) {
			caption += " · 设置完成后生效";
		}
		add(next, text(caption, 14, MUTED, false), 3);
		if (scheduler.store.resultAt() > 0) {
			add(next, text("上次 · " + format(scheduler.store.resultAt(), DAY) + " "
				+ format(scheduler.store.resultAt(), CLOCK) + " · " + scheduler.store.result(), 13, MUTED, false), 12);
		}
		add(page, next, 18);

		LinearLayout actions = row();
		Button create = button("＋ 新建任务", true);
		create.setOnClickListener(view -> edit(null));
		actions.addView(create, new LinearLayout.LayoutParams(0, -2, 1));
		Button open = button("立即打开", false);
		open.setEnabled(installed);
		open.setOnClickListener(view -> {
			if (!LaunchService.available()) {
				Toast.makeText(this, "请先在无障碍设置中开启「企业微信定时器」", Toast.LENGTH_LONG).show();
				return;
			}
			Toast.makeText(this, LaunchService.openWeCom(), Toast.LENGTH_SHORT).show();
		});
		LinearLayout.LayoutParams openPosition = new LinearLayout.LayoutParams(-2, -2);
		openPosition.leftMargin = dp(10);
		actions.addView(open, openPosition);
		add(page, actions, 12);

		if (!installed || !exact || !connected) {
			addSetup(installed, exact, connected);
		}

		add(page, text("定时任务", 18, INK, true), 24);
		LinearLayout list = panel();
		if (tasks.isEmpty()) {
			list.addView(text("还没有任务", 15, INK, true));
			add(list, text("新建一个时间段，每天在其中随机时间打开企业微信。", 14, MUTED, false), 6);
		} else {
			for (Task task : tasks) {
				if (list.getChildCount() > 0) {
					View rule = new View(this);
					rule.setBackgroundColor(LINE);
					list.addView(rule, new LinearLayout.LayoutParams(-1, dp(1)));
				}
				list.addView(taskRow(task));
			}
		}
		add(page, list, 10);
		add(page, text("息屏/锁屏时会自动唤醒并解锁（需设置锁屏密码）。", 13, MUTED, false), 14);
		Button help = button("运行帮助", false);
		help.setOnClickListener(view -> showHelp());
		LinearLayout.LayoutParams helpPosition = new LinearLayout.LayoutParams(-2, -2);
		helpPosition.topMargin = dp(8);
		page.addView(help, helpPosition);
		Button password = button(scheduler.store.unlockPassword().isEmpty() ? "设置锁屏密码" : "修改锁屏密码", false);
		password.setOnClickListener(view -> editPassword());
		LinearLayout.LayoutParams passwordPosition = new LinearLayout.LayoutParams(-2, -2);
		passwordPosition.topMargin = dp(8);
		page.addView(password, passwordPosition);
		Button remote = button("远程投屏", false);
		remote.setOnClickListener(view -> startRemoteCapture());
		LinearLayout.LayoutParams remotePosition = new LinearLayout.LayoutParams(-2, -2);
		remotePosition.topMargin = dp(8);
		page.addView(remote, remotePosition);
		LanPairingSettings lan = new LanPairingSettings(this);
		String pairingLabel = lan.configured() ? "修改局域网配对码" : "设置局域网配对码";
		if (lan.needsNewPin()) pairingLabel = "重新保存局域网配对码";
		Button pairing = button(pairingLabel, false);
		pairing.setOnClickListener(view -> editPairingPin(lan));
		add(page, pairing, 8);
		String pairingHint = lan.needsNewPin() ? "升级后需要重新保存一次四位配对码，可以继续使用原配对码。"
			: "设置四位配对码并开启远程投屏后，电脑可以在局域网内找到这部手机。";
		add(page, text(pairingHint, 13, MUTED, false), 6);
	}

	private void editPairingPin(LanPairingSettings settings) {
		EditText input = new EditText(this);
		input.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_VARIATION_PASSWORD);
		input.setFilters(new InputFilter[]{new InputFilter.LengthFilter(4)});
		input.setHint("四位数字");
		AlertDialog.Builder builder = new AlertDialog.Builder(this).setTitle("局域网配对码")
			.setView(input).setPositiveButton("保存", null).setNegativeButton("取消", null);
		if (settings.configured() || settings.needsNewPin()) {
			builder.setNeutralButton("关闭局域网连接", (dialog, which) -> {
				settings.clear();
				render();
			});
		}
		AlertDialog dialog = builder.show();
		Button save = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
		save.setOnClickListener(view -> {
			String pin = input.getText().toString();
			if (!pin.matches("[0-9]{4}")) {
				input.setError("请输入四位数字");
				return;
			}
			save.setEnabled(false);
			new Thread(() -> {
				try {
					settings.save(pin);
					runOnUiThread(() -> {
						if (isDestroyed()) return;
						dialog.dismiss();
						render();
					});
				} catch (Exception error) {
					runOnUiThread(() -> {
						if (isDestroyed()) return;
						save.setEnabled(true);
						input.setError("无法保存，请重试");
					});
				}
			}, "rc-save-pairing").start();
		});
	}

	private void startRemoteCapture() {
		MediaProjectionManager manager = getSystemService(MediaProjectionManager.class);
		startActivityForResult(manager.createScreenCaptureIntent(), REQ_CAPTURE);
	}

	@Override
	protected void onActivityResult(int requestCode, int resultCode, Intent data) {
		super.onActivityResult(requestCode, resultCode, data);
		if (requestCode != REQ_CAPTURE) {
			return;
		}
		if (resultCode == RESULT_OK && data != null) {
			Intent service = new Intent(this, RemoteControlService.class)
				.setAction(RemoteControlService.ACTION_START)
				.putExtra("resultCode", resultCode)
				.putExtra("data", data);
			startForegroundService(service);
			Toast.makeText(this, "投屏已启动，可从电脑连接", Toast.LENGTH_LONG).show();
		} else {
			Toast.makeText(this, "未授权屏幕采集", Toast.LENGTH_SHORT).show();
		}
	}

	private void editPassword() {
		EditText input = new EditText(this);
		input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
		input.setText(scheduler.store.unlockPassword());
		input.setHint("留空则息屏时不自动解锁");
		new AlertDialog.Builder(this).setTitle("锁屏密码（仅存于本机应用内）")
			.setView(input)
			.setPositiveButton("保存", (dialog, which) -> scheduler.store.setUnlockPassword(input.getText().toString()))
			.setNegativeButton("清除", (dialog, which) -> scheduler.store.setUnlockPassword(""))
			.setNeutralButton("取消", null).show();
	}

	private void addSetup(boolean installed, boolean exact, boolean connected) {
		LinearLayout setup = panel();
		setup.addView(text("启用自动打开", 16, INK, true));
		if (!installed) {
			add(setup, text("请先安装并启用企业微信。", 14, MUTED, false), 8);
		}
		if (Build.VERSION.SDK_INT >= 31 && !exact) {
			add(setup, text("允许设置精确闹钟，让任务按设定时间触发。", 14, MUTED, false), 8);
			Button allow = button("允许精确闹钟", false);
			allow.setOnClickListener(view -> openSettings(new Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM,
				Uri.fromParts("package", getPackageName(), null))));
			add(setup, allow, 8);
		}
		if (!connected) {
			add(setup, text("请在无障碍设置中开启「企业微信定时器」。服务会回到桌面并模拟点击图标来打开企业微信。", 14, MUTED, false), 8);
			Button allow = button("打开无障碍设置", false);
			allow.setOnClickListener(view -> openSettings(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)));
			add(setup, allow, 8);
		}
		add(page, setup, 12);
	}

	private View taskRow(Task task) {
		LinearLayout line = row();
		line.setMinimumHeight(dp(66));
		line.setPadding(0, dp(6), 0, dp(6));
		LinearLayout details = column();
		TextView time = text(range(task), 22, INK, false);
		time.setFontFeatureSettings("tnum");
		details.addView(time);
		details.addView(text(task.rule().label + " · " + taskStatus(task), 13, MUTED, false));
		line.addView(details, new LinearLayout.LayoutParams(0, -2, 1));
		Button manage = button("管理", false);
		manage.setContentDescription("管理 " + range(task) + " 的任务");
		manage.setOnClickListener(view -> manage(task));
		line.addView(manage, new LinearLayout.LayoutParams(-2, -2));
		return line;
	}

	private String taskStatus(Task task) {
		return task.nextAt() > 0 ? "已启用" : "已暂停";
	}

	private String range(Task task) {
		return CLOCK.format(task.start()) + "–" + CLOCK.format(task.end());
	}

	private void manage(Task task) {
		boolean active = task.nextAt() > 0;
		String[] actions = {"编辑任务", active ? "暂停任务" : "启用任务", "删除任务"};
		new AlertDialog.Builder(this).setTitle(range(task) + " · " + task.rule().label)
			.setItems(actions, (dialog, index) -> {
				switch (index) {
					case 0 -> edit(task);
					case 1 -> scheduler.save(task.withEnabled(!active));
					case 2 -> new AlertDialog.Builder(this).setTitle("删除这项任务？")
						.setNegativeButton("取消", null)
						.setPositiveButton("删除", (confirm, which) -> scheduler.delete(task)).show();
				}
			}).show();
	}

	private void edit(Task task) {
		new TaskEditor(this, task, scheduler::save).show();
	}

	private void showHelp() {
		new AlertDialog.Builder(this).setTitle("运行帮助")
			.setMessage("打开方式：先唤醒并解锁手机（需在本应用内设置锁屏密码），再回到桌面模拟真人点击企业微信图标。当前页找不到时会自动翻页查找，仍找不到则直接打开。\n\n"
				+ "定时任务在息屏/锁屏时也会尝试唤醒并解锁后打开；不再因锁屏而跳过。\n\n"
				+ getString(R.string.launch_service_description) + "\n\n"
				+ "若系统在重启后禁止恢复任务，打开一次本应用即可恢复未来的任务。")
			.setNeutralButton("应用信息", (dialog, which) -> openSettings(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
				Uri.fromParts("package", getPackageName(), null))))
			.setPositiveButton("完成", null).show();
	}

	private void openSettings(Intent intent) {
		try {
			startActivity(intent);
		} catch (ActivityNotFoundException | SecurityException error) {
			Toast.makeText(this, "请在手机的系统设置中开启所需权限", Toast.LENGTH_LONG).show();
		}
	}

	private static String format(long at, DateTimeFormatter formatter) {
		return formatter.format(Instant.ofEpochMilli(at).atZone(ZoneId.systemDefault()));
	}

	int dp(int value) {
		return Math.round(value * getResources().getDisplayMetrics().density);
	}

	LinearLayout column() {
		LinearLayout layout = new LinearLayout(this);
		layout.setOrientation(LinearLayout.VERTICAL);
		return layout;
	}

	private LinearLayout row() {
		LinearLayout layout = new LinearLayout(this);
		layout.setGravity(Gravity.CENTER_VERTICAL);
		return layout;
	}

	private LinearLayout panel() {
		LinearLayout layout = column();
		layout.setPadding(dp(16), dp(14), dp(16), dp(14));
		layout.setBackground(shape(Color.WHITE, LINE, 8));
		return layout;
	}

	void add(LinearLayout layout, View view, int topMargin) {
		LinearLayout.LayoutParams position = new LinearLayout.LayoutParams(-1, -2);
		position.topMargin = dp(topMargin);
		layout.addView(view, position);
	}

	private TextView text(String value, int size, int color, boolean medium) {
		TextView label = new TextView(this);
		label.setText(value);
		label.setTextSize(size);
		label.setTextColor(color);
		label.setTypeface(Typeface.create(medium ? "sans-serif-medium" : "sans-serif", Typeface.NORMAL));
		return label;
	}

	Button button(String label, boolean primary) {
		Button button = new Button(this);
		button.setText(label);
		button.setTextSize(14);
		button.setAllCaps(false);
		button.setMinWidth(0);
		button.setMinimumWidth(0);
		button.setMinimumHeight(dp(48));
		button.setPadding(dp(14), dp(8), dp(14), dp(8));
		button.setStateListAnimator(null);
		button.setTextColor(new ColorStateList(new int[][]{new int[]{-android.R.attr.state_enabled}, new int[]{}},
			new int[]{MUTED, primary ? Color.WHITE : INK}));
		button.setBackground(new RippleDrawable(ColorStateList.valueOf(primary ? 0x33FFFFFF : 0x16000000),
			shape(primary ? INK : Color.WHITE, primary ? INK : 0xFFD4D4D4, 6), null));
		return button;
	}

	private GradientDrawable shape(int fill, int stroke, int radius) {
		GradientDrawable background = new GradientDrawable();
		background.setColor(fill);
		background.setStroke(dp(1), stroke);
		background.setCornerRadius(dp(radius));
		return background;
	}
}
