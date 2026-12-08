package com.androidyc.wecomtimer;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.time.LocalTime;
import java.util.ArrayList;
import java.util.List;

final class TaskStore {
	static final String TASKS_KEY = "tasks";
	static final String RESULT_KEY = "result";
	final SharedPreferences preferences;
	private final SharedPreferences unlock;

	TaskStore(Context context) {
		preferences = context.getSharedPreferences("schedule", Context.MODE_PRIVATE);
		unlock = context.getSharedPreferences("unlock", Context.MODE_PRIVATE);
	}

	String unlockPassword() {
		return unlock.getString("password", "");
	}

	void setUnlockPassword(String value) {
		unlock.edit().putString("password", value).apply();
	}

	List<Task> read() {
		List<Task> tasks = new ArrayList<>();
		try {
			JSONArray rows = new JSONArray(preferences.getString(TASKS_KEY, "[]"));
			for (int index = 0; index < rows.length(); index++) {
				JSONObject row = rows.getJSONObject(index);
				String start = row.optString("start", row.optString("time", "09:00"));
				String end = row.optString("end", row.optString("time", start));
				String rule = row.optString("rule", "DAILY");
				if ("ONCE".equals(rule)) {
					rule = "DAILY";
				}
				tasks.add(new Task(row.getString("id"), LocalTime.parse(start), LocalTime.parse(end),
					Task.Rule.valueOf(rule), row.getBoolean("enabled"), row.getLong("nextAt"), row.getLong("lastAt")));
			}
		} catch (JSONException error) {
			throw new IllegalStateException("Unable to read saved tasks", error);
		}
		return tasks;
	}

	void write(List<Task> tasks) {
		JSONArray rows = new JSONArray();
		try {
			for (Task task : tasks) {
				JSONObject row = new JSONObject();
				row.put("id", task.id());
				row.put("start", task.start().toString());
				row.put("end", task.end().toString());
				row.put("rule", task.rule().name());
				row.put("enabled", task.enabled());
				row.put("nextAt", task.nextAt());
				row.put("lastAt", task.lastAt());
				rows.put(row);
			}
		} catch (JSONException error) {
			throw new IllegalStateException("Unable to encode tasks", error);
		}
		preferences.edit().putString(TASKS_KEY, rows.toString()).apply();
	}

	void recordResult(long at, String result) {
		preferences.edit().putLong("last_result_at", at).putString(RESULT_KEY, result).apply();
	}

	long resultAt() {
		return preferences.getLong("last_result_at", 0);
	}

	String result() {
		return preferences.getString(RESULT_KEY, "");
	}
}
