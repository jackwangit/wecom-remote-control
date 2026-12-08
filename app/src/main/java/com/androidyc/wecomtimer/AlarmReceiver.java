package com.androidyc.wecomtimer;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

public class AlarmReceiver extends BroadcastReceiver {
	@Override
	public void onReceive(Context context, Intent intent) {
		long now = System.currentTimeMillis();
		if ("com.androidyc.wecomtimer.TEST_OPEN".equals(intent.getAction())) {
			String result = LaunchService.openWeCom();
			new TaskScheduler(context).store.recordResult(now, result);
			LaunchService.trace(context, "TEST_OPEN immediate=" + result);
			return;
		}
		long due = intent.getLongExtra(TaskScheduler.EXTRA_DUE, 0);
		TaskScheduler scheduler = new TaskScheduler(context);
		if (!scheduler.takeDueTasks(due, now)) {
			LaunchService.trace(context, "alarm skipped due=" + due + " now=" + now);
			return;
		}
		// 息屏/锁屏不再跳过：由无障碍服务负责唤醒屏幕、解锁后再拟真打开。
		String result = LaunchService.openWeCom();
		scheduler.store.recordResult(now, result);
		LaunchService.trace(context, "alarm fired due=" + due + " immediate=" + result);
	}
}