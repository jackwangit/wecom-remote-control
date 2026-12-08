package com.androidyc.wecomtimer;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.concurrent.ThreadLocalRandom;

record Task(String id, LocalTime start, LocalTime end, Rule rule, boolean enabled, long nextAt, long lastAt) {
	enum Rule {
		DAILY("每天"), WEEKDAYS("仅工作日");

		final String label;

		Rule(String label) {
			this.label = label;
		}
	}

	long nextAfter(long after, ZoneId zone) {
		return schedule(after, zone, true);
	}

	/** 已排定的未来时间保持不变（当天随机点选定后固定），否则重新摇一个。 */
	Task plan(long after, ZoneId zone) {
		if (nextAt > after) {
			return this;
		}
		return new Task(id, start, end, rule, enabled, nextAfter(after, zone), lastAt);
	}

	Task withEnabled(boolean value) {
		return new Task(id, start, end, rule, value, 0, lastAt);
	}

	/** 触发后排下一天（跳过今天），且与刚触发的分钟至少相差 1 分钟。 */
	Task afterAlarm(long now, ZoneId zone) {
		Task base = new Task(id, start, end, rule, true, 0, nextAt);
		long next = base.schedule(now, zone, false);
		return new Task(id, start, end, rule, true, next, nextAt);
	}

	private long schedule(long after, ZoneId zone, boolean includeToday) {
		if (!enabled) {
			return 0;
		}
		int startMin = start.getHour() * 60 + start.getMinute();
		int endMin = end.getHour() * 60 + end.getMinute();
		if (endMin < startMin) {
			return 0;
		}
		ZonedDateTime afterZ = Instant.ofEpochMilli(after).atZone(zone);
		LocalDate today = afterZ.toLocalDate();
		int afterMin = afterZ.getHour() * 60 + afterZ.getMinute();
		Integer prevMin = lastAt > 0 ? minuteOfDay(lastAt, zone) : null;
		LocalDate day = includeToday ? today : today.plusDays(1);
		for (int guard = 0; guard < 400; guard++) {
			boolean weekday = day.getDayOfWeek().getValue() <= 5;
			if (rule == Rule.DAILY || weekday) {
				int lower = includeToday && day.equals(today) ? Math.max(startMin, afterMin + 1) : startMin;
				if (lower <= endMin) {
					int chosen = pickMinute(lower, endMin, prevMin);
					return day.atTime(LocalTime.of(chosen / 60, chosen % 60)).atZone(zone).toInstant().toEpochMilli();
				}
			}
			day = day.plusDays(1);
		}
		return 0;
	}

	/** 在 [lower, upper] 内均匀随机；尽量避开前一天的分钟（差≥1分钟），范围太窄时退化为任意随机。 */
	private static int pickMinute(int lower, int upper, Integer prevMin) {
		int count = upper - lower + 1;
		if (prevMin != null && prevMin >= lower && prevMin <= upper && count > 1) {
			int chosen = lower + ThreadLocalRandom.current().nextInt(count - 1);
			return chosen >= prevMin ? chosen + 1 : chosen;
		}
		return ThreadLocalRandom.current().nextInt(lower, upper + 1);
	}

	private static int minuteOfDay(long at, ZoneId zone) {
		ZonedDateTime z = Instant.ofEpochMilli(at).atZone(zone);
		return z.getHour() * 60 + z.getMinute();
	}
}