package com.androidyc.wecomtimer;

import android.app.Activity;
import android.app.KeyguardManager;
import android.content.Context;
import android.content.Intent;
import android.media.projection.MediaProjectionConfig;
import android.media.projection.MediaProjectionManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;

public final class UsbProjectionActivity extends Activity {
	static final String REQUEST = "request";
	private static final int CAPTURE_REQUEST = 1;
	private static final long CONFIRM_TIMEOUT_MS = 90_000;
	private static UsbProjectionActivity pending;
	private final Handler handler = new Handler(Looper.getMainLooper());
	private final Runnable expire = this::cancel;
	private String request;
	private String permissionPackage;
	private boolean confirming;

	@Override
	protected void onCreate(Bundle state) {
		super.onCreate(state);
		request = getIntent().getStringExtra(REQUEST);
		if (state != null || request == null || !request.matches("[a-f0-9]{32}")
			|| pending != null || !screenReady(this) || !LaunchService.available() || RemoteControlService.isProjecting()) {
			finish();
			return;
		}
		MediaProjectionManager manager = getSystemService(MediaProjectionManager.class);
		Intent permission = Build.VERSION.SDK_INT >= 34
			? manager.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay())
			: manager.createScreenCaptureIntent();
		if (permission.getComponent() == null) {
			finish();
			return;
		}
		permissionPackage = permission.getComponent().getPackageName();
		pending = this;
		handler.postDelayed(expire, CONFIRM_TIMEOUT_MS);
		startActivityForResult(permission, CAPTURE_REQUEST);
	}

	static boolean screenReady(Context context) {
		return context.getSystemService(PowerManager.class).isInteractive()
			&& !context.getSystemService(KeyguardManager.class).isKeyguardLocked();
	}

	static String state(Context context, String request, boolean confirm) {
		if (RemoteControlService.isProjecting()) return "active";
		if (!screenReady(context)) return "locked";
		if (!LaunchService.available()) return "accessibility";
		UsbProjectionActivity activity = pending;
		if (activity == null) return "missing";
		if (!activity.request.equals(request)) return "other-request";
		if (activity.confirming) return "confirming";
		if (!LaunchService.projectionPrompt(activity.permissionPackage, activity.getString(R.string.app_name), confirm)) {
			return "waiting";
		}
		if (!confirm) return "ready";
		activity.confirming = true;
		return "confirming";
	}

	static void cancel(String request) {
		if (pending != null && pending.request.equals(request) && !pending.confirming) pending.cancel();
	}

	private void cancel() {
		finishActivity(CAPTURE_REQUEST);
		finish();
	}

	@Override
	protected void onActivityResult(int code, int result, Intent data) {
		super.onActivityResult(code, result, data);
		if (code != CAPTURE_REQUEST) return;
		if (result == RESULT_OK && data != null) RemoteControlService.startProjection(this, result, data);
		finish();
	}

	@Override
	protected void onDestroy() {
		handler.removeCallbacks(expire);
		if (pending == this) pending = null;
		super.onDestroy();
	}
}
