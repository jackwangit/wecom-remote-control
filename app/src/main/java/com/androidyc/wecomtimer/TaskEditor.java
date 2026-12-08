package com.androidyc.wecomtimer;

import android.app.AlertDialog;
import android.view.Gravity;
import android.view.View;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.NumberPicker;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;

import java.time.LocalTime;
import java.time.ZoneId;
import java.util.Arrays;
import java.util.Locale;
import java.util.UUID;
import java.util.function.Consumer;

final class TaskEditor {
	private final MainActivity activity;
	private final Task existing;
	private final Consumer<Task> save;
	private LocalTime start;
	private LocalTime end;

	TaskEditor(MainActivity activity, Task existing, Consumer<Task> save) {
		this.activity = activity;
		this.existing = existing;
		this.save = save;
		if (existing == null) {
			LocalTime suggestion = LocalTime.now().plusMinutes(5).withSecond(0).withNano(0);
			start = suggestion;
			end = suggestion.plusMinutes(30);
		} else {
			start = existing.start();
			end = existing.end();
		}
	}

	void show() {
		LinearLayout form = activity.column();
		form.setPadding(activity.dp(24), activity.dp(12), activity.dp(24), activity.dp(8));
		Task.Rule[] rules = Task.Rule.values();
		String[] labels = Arrays.stream(rules).map(rule -> rule.label).toArray(String[]::new);
		Spinner repeat = new Spinner(activity);
		ArrayAdapter<String> options = new ArrayAdapter<>(activity, android.R.layout.simple_spinner_item, labels);
		options.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
		repeat.setAdapter(options);
		repeat.setMinimumHeight(activity.dp(48));
		repeat.setSelection(existing == null ? 0 : existing.rule().ordinal());
		form.addView(label("重复方式"));
		activity.add(form, repeat, 4);

		Button chooseStart = activity.button(MainActivity.CLOCK.format(start), false);
		chooseStart.setOnClickListener(view -> pickTime(start, value -> {
			start = value;
			chooseStart.setText(MainActivity.CLOCK.format(start));
		}));
		activity.add(form, label("开始时间"), 10);
		activity.add(form, chooseStart, 4);

		Button chooseEnd = activity.button(MainActivity.CLOCK.format(end), false);
		chooseEnd.setOnClickListener(view -> pickTime(end, value -> {
			end = value;
			chooseEnd.setText(MainActivity.CLOCK.format(end));
		}));
		activity.add(form, label("结束时间"), 10);
		activity.add(form, chooseEnd, 4);

		activity.add(form, label("每天会在该时间段内随机选一个时间打开，且与前一天至少相差 1 分钟。"), 10);
		TextView error = label("结束时间不能早于开始时间。");
		error.setTextColor(0xFF9E2323);
		error.setVisibility(View.GONE);
		activity.add(form, error, 8);

		ScrollView scroll = new ScrollView(activity);
		scroll.addView(form);
		AlertDialog dialog = new AlertDialog.Builder(activity)
			.setTitle(existing == null ? "新建任务" : "编辑任务")
			.setView(scroll)
			.setNegativeButton("取消", null)
			.setPositiveButton(existing == null ? "保存" : "保存并启用", null).create();
		dialog.show();
		dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
			if (end.isBefore(start)) {
				error.setVisibility(View.VISIBLE);
				return;
			}
			String id = existing == null ? UUID.randomUUID().toString() : existing.id();
			Task task = new Task(id, start, end, rules[repeat.getSelectedItemPosition()], true, 0, 0);
			if (task.nextAfter(System.currentTimeMillis(), ZoneId.systemDefault()) == 0) {
				error.setVisibility(View.VISIBLE);
				return;
			}
			save.accept(task);
			dialog.dismiss();
		});
	}

	private void pickTime(LocalTime initial, Consumer<LocalTime> onPick) {
		LinearLayout row = new LinearLayout(activity);
		row.setOrientation(LinearLayout.HORIZONTAL);
		row.setGravity(Gravity.CENTER);
		row.setPadding(activity.dp(24), activity.dp(16), activity.dp(24), activity.dp(8));
		NumberPicker hour = new NumberPicker(activity);
		hour.setMinValue(0);
		hour.setMaxValue(23);
		hour.setValue(initial.getHour());
		hour.setFormatter(value -> String.format(Locale.CHINA, "%02d", value));
		NumberPicker minute = new NumberPicker(activity);
		minute.setMinValue(0);
		minute.setMaxValue(59);
		minute.setValue(initial.getMinute());
		minute.setFormatter(value -> String.format(Locale.CHINA, "%02d", value));
		TextView colon = new TextView(activity);
		colon.setText(":");
		colon.setTextSize(24);
		colon.setPadding(activity.dp(10), 0, activity.dp(10), 0);
		row.addView(hour);
		row.addView(colon);
		row.addView(minute);
		new AlertDialog.Builder(activity).setTitle("选择时间")
			.setView(row)
			.setPositiveButton("确定", (dialog, which) -> onPick.accept(LocalTime.of(hour.getValue(), minute.getValue())))
			.setNegativeButton("取消", null).show();
	}

	private TextView label(String text) {
		TextView label = new TextView(activity);
		label.setText(text);
		label.setTextSize(14);
		return label;
	}
}