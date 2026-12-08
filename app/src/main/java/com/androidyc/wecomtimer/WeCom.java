package com.androidyc.wecomtimer;

import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.util.Log;

final class WeCom {
	private static final String PACKAGE = "com.tencent.wework";

	static boolean available(Context context) {
		return launchIntent(context) != null;
	}

	static String open(Context context) {
		Intent launch = launchIntent(context);
		if (launch == null) {
			return "未找到可打开的企业微信";
		}
		try {
			context.startActivity(launch);
			return "已请求打开企业微信";
		} catch (ActivityNotFoundException | SecurityException error) {
			Log.w(TaskScheduler.LOG_TAG, "Unable to start WeCom", error);
			return "系统拒绝打开企业微信";
		}
	}

	private static Intent launchIntent(Context context) {
		return context.getPackageManager().getLaunchIntentForPackage(PACKAGE);
	}
}
