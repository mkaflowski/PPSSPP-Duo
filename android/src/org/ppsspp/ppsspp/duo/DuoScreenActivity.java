package org.ppsspp.ppsspp.duo;

import android.app.Activity;
import android.content.Context;
import android.os.Build;
import android.os.Bundle;
import android.view.Display;
import android.view.MotionEvent;
import android.view.Window;

// Hosts the second screen on a display that won't take a Presentation. Android only lets a
// Presentation onto a display with Display.FLAG_PRESENTATION, and display 0 never has it, so with
// Swap screens (the game on the other display) the second screen goes here, launched by DuoManager
// on display 0 in a task of its own.
//
// The window is not focusable, like the Presentation's: touching it doesn't take the gamepad from
// the game. DuoManager owns it: it hands over the DuoScreen when we're created and finishes us when
// the second screen goes away. Started any other way (the system restoring it), it just finishes.
public final class DuoScreenActivity extends Activity implements DuoScreen.Host {
	private DuoScreen screen;
	// Set when DuoManager finishes us, as opposed to the user or the system.
	private boolean closedByManager;

	@Override
	protected void onCreate(Bundle savedInstanceState) {
		super.onCreate(savedInstanceState);
		screen = DuoManager.attachScreenActivity(this);
		if (screen == null) {
			finish();
			return;
		}
		setContentView(screen.create());
	}

	@Override
	protected void onStart() {
		super.onStart();
		if (screen != null) {
			screen.start();
		}
	}

	@Override
	protected void onStop() {
		if (screen != null) {
			screen.stop();
		}
		super.onStop();
		if (!isFinishing()) {
			// Something covered us on display 0 (Home, another app). Don't linger in the background:
			// DuoManager shows the second screen again when it can.
			finish();
		}
	}

	@Override
	protected void onDestroy() {
		super.onDestroy();
		if (screen != null) {
			DuoManager.screenActivityGone(this, closedByManager);
			screen = null;
		}
	}

	void closeFromManager() {
		closedByManager = true;
		finish();
	}

	@Override
	public void onBackPressed() {
		// Not focusable, so this shouldn't come. Closing the second screen is in its settings.
	}

	@Override
	public boolean dispatchTouchEvent(MotionEvent ev) {
		if (screen == null) {
			return super.dispatchTouchEvent(ev);
		}
		return screen.dispatchTouchEvent(ev);
	}

	// DuoScreen.Host

	@Override
	public Context hostContext() {
		return this;
	}

	@Override
	public Window hostWindow() {
		return getWindow();
	}

	@Override
	@SuppressWarnings("deprecation")
	public Display hostDisplay() {
		if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
			Display d = getDisplay();
			if (d != null) {
				return d;
			}
		}
		return getWindowManager().getDefaultDisplay();
	}

	@Override
	public boolean superDispatchTouchEvent(MotionEvent ev) {
		return super.dispatchTouchEvent(ev);
	}
}
