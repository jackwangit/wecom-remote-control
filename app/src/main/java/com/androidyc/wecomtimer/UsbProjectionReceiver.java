package com.androidyc.wecomtimer;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

public final class UsbProjectionReceiver extends BroadcastReceiver {
	@Override
	public void onReceive(Context context, Intent intent) {
		String request = intent.getStringExtra(UsbProjectionActivity.REQUEST);
		String action = intent.getAction();
		if (action == null) return;
		switch (action) {
			case "com.androidyc.wecomtimer.USB_WAKE" -> {
				LaunchService.wakeDisplay(context);
				setResultData("wake-requested");
			}
			case "com.androidyc.wecomtimer.USB_PROJECTION_STATUS" ->
				setResultData(UsbProjectionActivity.state(context, request, false));
			case "com.androidyc.wecomtimer.USB_PROJECTION_CONFIRM" ->
				setResultData(UsbProjectionActivity.state(context, request, true));
			case "com.androidyc.wecomtimer.USB_PROJECTION_CANCEL" -> {
				UsbProjectionActivity.cancel(request);
				setResultData("closed");
			}
			default -> setResultData("unknown-action");
		}
	}
}
