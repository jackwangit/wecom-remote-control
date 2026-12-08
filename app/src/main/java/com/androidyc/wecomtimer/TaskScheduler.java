package com.androidyc.wecomtimer;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.util.Log;

import java.time.ZoneId;
import java.util.List;
import java.util.concurrent.TimeUnit;

final class TaskScheduler {
	static final String LOG_TAG = "WeComTimer";
	static final String EXTRA_DUE = "due";
	private static final long LATE_LIMIT = TimeUnit.MINUTES.toMillis(5);
	private static final int REQUEST_ALARM = 1;
	private static final int ALARM_FLAGS = PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_ONE_SHOT;
	private final Context context;
	private final AlarmManager alarms;
	final TaskStore store;

	TaskScheduler(Context context) {
		this.context = context;
		alarms = context.getSystemService(AlarmManager.class);
		store = new TaskStore(context);
	}

	boolean allowed() {
		return Build.VERSION.SDK_INT < Build.VERSION_CODES.S || alarms.canScheduleExactAlarms();
	}

	void save(Task task) {
		List<Task> tasks = store.read();
		tasks.removeIf(current -> current.id().equals(task.id()));
		tasks.add(task.plan(System.currentTimeMillis(), ZoneId.systemDefault()));
		update(tasks);
	}

	void delete(Task task) {
		List<Task> tasks = store.read();
		tasks.removeIf(current -> current.id().equals(task.id()));
		update(tasks);
	}

	void restoreIfMissing() {
		if (allowed() && alarm(0, PendingIntent.FLAG_NO_CREATE) == null) {
			restore();
		}
	}

	void restore() {
		long now = System.currentTimeMillis();
		ZoneId zone = ZoneId.systemDefault();
		List<Task> tasks = store.read();
		tasks.replaceAll(task -> task.plan(now, zone));
		update(tasks);
	}

	boolean takeDueTasks(long due, long now) {
		List<Task> tasks = store.read();
		if (due <= 0 || due != earliest(tasks) || due > now) {
			// A delivered one-shot PendingIntent is already spent, so restore the current plan.
			arm(tasks);
			return false;
		}
		boolean launch = tasks.stream().anyMatch(task -> task.nextAt() > 0
			&& task.nextAt() <= now && now - task.nextAt() <= LATE_LIMIT);
		ZoneId zone = ZoneId.systemDefault();
		tasks.replaceAll(task -> task.nextAt() > 0 && task.nextAt() <= now
			? task.afterAlarm(now, zone) : task);
		update(tasks);
		if (!launch) {
			store.recordResult(now, "系统延迟过久，已跳过");
		}
		return launch;
	}

	static long earliest(List<Task> tasks) {
		return tasks.stream().mapToLong(Task::nextAt).filter(at -> at > 0).min().orElse(0);
	}

	private void update(List<Task> tasks) {
		store.write(tasks);
		arm(tasks);
	}

	private void arm(List<Task> tasks) {
		long due = earliest(tasks);
		if (due == 0 || !allowed()) {
			PendingIntent current = alarm(0, PendingIntent.FLAG_NO_CREATE);
			if (current != null) {
				alarms.cancel(current);
				current.cancel();
			}
			return;
		}
		PendingIntent trigger = alarm(due, PendingIntent.FLAG_UPDATE_CURRENT);
		PendingIntent show = PendingIntent.getActivity(context, 2,
			new Intent(context, MainActivity.class), PendingIntent.FLAG_IMMUTABLE);
		try {
			// 用闹钟级别（setAlarmClock），豁免 Doze/省电推迟，息屏时也能按时触发。
			alarms.setAlarmClock(new AlarmManager.AlarmClockInfo(due, show), trigger);
			Log.i(LOG_TAG, "Armed alarm-clock due=" + due);
		} catch (SecurityException error) {
			trigger.cancel();
			Log.w(LOG_TAG, "Exact alarm permission unavailable", error);
		}
	}

	private PendingIntent alarm(long due, int flags) {
		Intent target = new Intent(context, AlarmReceiver.class).putExtra(EXTRA_DUE, due);
		return PendingIntent.getBroadcast(context, REQUEST_ALARM, target, ALARM_FLAGS | flags);
	}
}
