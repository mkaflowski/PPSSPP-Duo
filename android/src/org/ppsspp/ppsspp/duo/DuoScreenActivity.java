package org.ppsspp.ppsspp.duo;

import android.app.Activity;
import android.content.Context;
import android.os.Build;
import android.os.Bundle;
import android.view.Display;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.Window;
import android.view.WindowManager;

// Hosts the second screen on a display that won't take a Presentation. Android only lets a
// Presentation onto a display with Display.FLAG_PRESENTATION, and display 0 never has it, so with
// Swap screens (the game on the other display) the second screen goes here, launched by DuoManager
// on display 0 in a task of its own.
//
// Unlike the Presentation, the window is focusable. Display 0 becomes the top focused display when
// we're launched there, and keys go to the top display's focused window: with a non-focusable window
// the system has nowhere to send them and the app ANRs ("does not have a focused window", seen on the
// Thor). So we take the keys and hand them, and the gamepad's motion events, to the game's activity.
// DuoManager owns it: it hands over the DuoScreen when we're created and finishes us when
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
		// DuoScreen makes its window non-focusable, which is right for a Presentation only.
		getWindow().clearFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE);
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

	// Every key belongs to the game, Back included (its pause menu).
	@Override
	public boolean dispatchKeyEvent(KeyEvent event) {
		Activity game = DuoManager.gameActivity();
		if (game != null) {
			return game.dispatchKeyEvent(event);
		}
		return true;
	}

	// The gamepad's sticks and triggers. Mouse and touchpad stay ours.
	@Override
	public boolean dispatchGenericMotionEvent(MotionEvent ev) {
		Activity game = DuoManager.gameActivity();
		if (game != null && (ev.getSource() & InputDevice.SOURCE_CLASS_POINTER) == 0) {
			return game.dispatchGenericMotionEvent(ev);
		}
		return super.dispatchGenericMotionEvent(ev);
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
