package org.ppsspp.ppsspp.duo;

import android.app.Presentation;
import android.content.Context;
import android.os.Bundle;
import android.view.Display;
import android.view.MotionEvent;
import android.view.Window;

import java.util.List;

// Hosts the second screen on a display that takes a Presentation, which is one with
// Display.FLAG_PRESENTATION: never display 0. See DuoScreenActivity for that one.
final class DuoPresentation extends Presentation implements DuoScreen.Host {
	private final DuoScreen screen;

	DuoPresentation(Context outerContext, Display display, DuoSettings settings, List<DuoMod> mods, DuoScreen.Listener listener) {
		super(outerContext, display, android.R.style.Theme_Material_NoActionBar_Fullscreen);
		screen = new DuoScreen(this, settings, mods, listener);
	}

	DuoScreen getScreen() {
		return screen;
	}

	@Override
	protected void onCreate(Bundle savedInstanceState) {
		super.onCreate(savedInstanceState);
		setContentView(screen.create());
	}

	@Override
	protected void onStart() {
		super.onStart();
		screen.start();
	}

	@Override
	protected void onStop() {
		screen.stop();
		super.onStop();
	}

	@Override
	public boolean dispatchTouchEvent(MotionEvent ev) {
		return screen.dispatchTouchEvent(ev);
	}

	// DuoScreen.Host

	@Override
	public Context hostContext() {
		return getContext();
	}

	@Override
	public Window hostWindow() {
		return getWindow();
	}

	@Override
	public Display hostDisplay() {
		return getDisplay();
	}

	@Override
	public boolean superDispatchTouchEvent(MotionEvent ev) {
		return super.dispatchTouchEvent(ev);
	}
}
