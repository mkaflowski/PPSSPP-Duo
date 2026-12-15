package org.ppsspp.ppsspp.duo;

import android.app.Activity;
import android.app.ActivityOptions;
import android.content.Context;
import android.content.Intent;
import android.hardware.display.DisplayManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.Display;
import android.view.WindowManager;

import org.ppsspp.ppsspp.NativeApp;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

// Owns the second screen: picks the display, shows and dismisses it, and follows display hotplug and
// the activity lifecycle. Driven by PpssppActivity, UI thread only.
//
// The second screen is a Presentation where the display takes one (FLAG_PRESENTATION), else
// DuoScreenActivity: that's display 0 when Swap screens has put the game on the other display.
// It's shown between onStart and onStop and survives onPause, so a dialog or a permission prompt on
// the main screen doesn't blank it.
public final class DuoManager implements DisplayManager.DisplayListener, DuoScreen.Listener {
	private static final String TAG = "PPSSPPDuo";
	// Display events come in bursts (added, then changed a few times while the panel powers up).
	private static final long REFRESH_DEBOUNCE_MS = 300;

	// Marks the intent we send ourselves to move the game to another display. PpssppActivity
	// ignores it in onNewIntent.
	public static final String EXTRA_MOVE_DISPLAY = "org.ppsspp.ppssppduo.MOVE_DISPLAY";

	// The display we last asked the system to move the game to, or -1. Static because the move
	// recreates the activity. If the system ignored the request we'd otherwise ask again on every
	// display event; it's cleared when the setting changes or a display comes or goes.
	private static int moveAttemptedTo = -1;

	// How long DuoScreenActivity gets to come up before we count the display as failed.
	private static final long ACTIVITY_START_TIMEOUT_MS = 3000;
	// Times DuoScreenActivity may be put back after something else covered it, before we leave
	// display 0 alone. Reset by display and settings changes.
	private static final int MAX_ACTIVITY_RESTORES = 3;

	// The manager of the started PpssppActivity, which DuoScreenActivity reports to.
	private static DuoManager active;

	private final Activity activity;
	private final DisplayManager displayManager;
	private final DuoSettings settings;
	private final List<DuoMod> mods;
	private final Handler handler = new Handler(Looper.getMainLooper());

	// Displays that threw on show(). Cleared when displays are added or removed.
	private final Set<Integer> failedDisplays = new HashSet<>();

	// What shows the second screen now, or null.
	private Shown shown;
	private boolean started;
	private boolean paused;
	private int activityRestores;

	// The second screen, in whichever window has it.
	private interface Shown {
		int displayId();
		boolean isShowing();
		void close();
		void onHostPause();
		void onHostResume();
	}

	private final class PresentationShown implements Shown {
		final DuoPresentation presentation;

		PresentationShown(DuoPresentation presentation) {
			this.presentation = presentation;
		}

		@Override
		public int displayId() {
			return presentation.getDisplay().getDisplayId();
		}

		@Override
		public boolean isShowing() {
			return presentation.isShowing();
		}

		@Override
		public void close() {
			try {
				presentation.dismiss();
			} catch (IllegalArgumentException e) {
				// The window is already gone (display removed under us).
				Log.w(TAG, "dismiss: " + e);
			}
		}

		@Override
		public void onHostPause() {
			presentation.getScreen().onHostPause();
		}

		@Override
		public void onHostResume() {
			presentation.getScreen().onHostResume();
		}
	}

	// From the launch until DuoScreenActivity is gone. activity and screen are null until it's created.
	private final class ActivityShown implements Shown {
		final int displayId;
		DuoScreenActivity activity;
		DuoScreen screen;

		ActivityShown(int displayId) {
			this.displayId = displayId;
		}

		@Override
		public int displayId() {
			return displayId;
		}

		@Override
		public boolean isShowing() {
			return true;
		}

		@Override
		public void close() {
			handler.removeCallbacks(activityTimeoutRunnable);
			if (activity != null) {
				activity.closeFromManager();
			}
			// Still launching: attachScreenActivity turns it away, as we're no longer `shown`.
		}

		@Override
		public void onHostPause() {
			if (screen != null) {
				screen.onHostPause();
			}
		}

		@Override
		public void onHostResume() {
			if (screen != null) {
				screen.onHostResume();
			}
		}
	}

	public DuoManager(Activity activity) {
		this.activity = activity;
		this.displayManager = (DisplayManager)activity.getSystemService(Context.DISPLAY_SERVICE);
		this.settings = new DuoSettings(activity);
		this.mods = DuoModRegistry.createAll();
	}

	public void onStart() {
		started = true;
		active = this;
		activityRestores = 0;
		if (displayManager != null) {
			displayManager.registerDisplayListener(this, handler);
		}
		scheduleRefresh(0);
	}

	public void onStop() {
		started = false;
		if (displayManager != null) {
			displayManager.unregisterDisplayListener(this);
		}
		handler.removeCallbacks(refreshRunnable);
		dismiss();
		if (active == this) {
			active = null;
		}
	}

	public void onPause() {
		paused = true;
		if (shown != null) {
			shown.onHostPause();
		}
	}

	public void onResume() {
		paused = false;
		if (shown != null) {
			shown.onHostResume();
		}
	}

	public void onDestroy() {
		onStop();
	}

	// g_Config.bDualScreen changed (System settings).
	public void onConfigChanged() {
		moveAttemptedTo = -1;
		activityRestores = 0;
		scheduleRefresh(0);
	}

	@Override
	public void onDisplayConfigChanged() {
		// Called from inside the second screen; don't dismiss it in the middle of a click handler.
		moveAttemptedTo = -1;
		activityRestores = 0;
		scheduleRefresh(0);
	}

	@Override
	public void onDisplayAdded(int displayId) {
		failedDisplays.clear();
		moveAttemptedTo = -1;
		activityRestores = 0;
		scheduleRefresh(REFRESH_DEBOUNCE_MS);
	}

	@Override
	public void onDisplayRemoved(int displayId) {
		failedDisplays.clear();
		moveAttemptedTo = -1;
		activityRestores = 0;
		scheduleRefresh(REFRESH_DEBOUNCE_MS);
	}

	@Override
	public void onDisplayChanged(int displayId) {
		// Includes the panel turning off and on. refresh() is cheap when nothing changed.
		scheduleRefresh(REFRESH_DEBOUNCE_MS);
	}

	private final Runnable refreshRunnable = this::refresh;

	private void scheduleRefresh(long delayMs) {
		handler.removeCallbacks(refreshRunnable);
		handler.postDelayed(refreshRunnable, delayMs);
	}

	private boolean isEnabled() {
		return "1".equals(NativeApp.queryConfig("dualScreen"));
	}

	@SuppressWarnings("deprecation")
	private int activityDisplayId() {
		if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
			Display d = activity.getDisplay();
			if (d != null) {
				return d.getDisplayId();
			}
		}
		WindowManager wm = activity.getWindowManager();
		Display d = wm != null ? wm.getDefaultDisplay() : null;
		return d != null ? d.getDisplayId() : Display.DEFAULT_DISPLAY;
	}

	private void refresh() {
		if (!started || activity.isFinishing() || displayManager == null) {
			return;
		}

		if (moveGameIfNeeded()) {
			return;
		}

		List<Display> candidates = isEnabled()
			? DuoDisplayPicker.candidates(displayManager, activityDisplayId(), settings.getPreferredDisplay(), failedDisplays)
			: java.util.Collections.emptyList();

		if (shown != null) {
			boolean stillBest = !candidates.isEmpty()
				&& candidates.get(0).getDisplayId() == shown.displayId()
				&& shown.isShowing();
			if (stillBest) {
				return;
			}
			dismiss();
		}

		for (Display display : candidates) {
			if (show(display)) {
				return;
			}
			failedDisplays.add(display.getDisplayId());
		}
		if (candidates.isEmpty()) {
			Log.i(TAG, isEnabled() ? "No secondary display" : "Second screen disabled");
		}
	}

	// Puts the game on the display the "game on the second screen" setting asks for. Returns true if
	// it asked the system to move the game; the activity is then recreated on the new display and
	// shows the second screen from there.
	private boolean moveGameIfNeeded() {
		if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
			return false;
		}
		int current = activityDisplayId();
		int target;
		if (isEnabled() && settings.getGameOnSecondDisplay()) {
			if (current != Display.DEFAULT_DISPLAY) {
				return false;
			}
			List<Display> others = DuoDisplayPicker.candidates(displayManager, Display.DEFAULT_DISPLAY,
				settings.getPreferredDisplay(), java.util.Collections.emptySet());
			if (others.isEmpty()) {
				return false;
			}
			target = others.get(0).getDisplayId();
		} else {
			// Back to the main display, also when the second screen is turned off.
			if (current == Display.DEFAULT_DISPLAY) {
				return false;
			}
			target = Display.DEFAULT_DISPLAY;
		}
		if (target == moveAttemptedTo) {
			// Already asked, and we're still not there.
			return false;
		}
		moveAttemptedTo = target;

		Display targetDisplay = displayManager.getDisplay(target);
		Log.i(TAG, "Moving the game from display " + current + " to " +
			(targetDisplay != null ? DuoDisplayPicker.describe(targetDisplay) : "#" + target));
		// The second screen may be on the target display, and it would sit on top of the game.
		dismiss();
		try {
			Intent intent = new Intent(activity, activity.getClass());
			intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
			intent.putExtra(EXTRA_MOVE_DISPLAY, true);
			ActivityOptions options = ActivityOptions.makeBasic();
			options.setLaunchDisplayId(target);
			activity.startActivity(intent, options.toBundle());
		} catch (RuntimeException e) {
			// SecurityException if the system won't launch on that display.
			Log.w(TAG, "Couldn't move the game to display " + target + ": " + e);
			return false;
		}
		// If the system ignores the request nothing else happens, so check again in a moment.
		scheduleRefresh(1000);
		return true;
	}

	private boolean show(Display display) {
		Log.i(TAG, "Showing second screen on " + DuoDisplayPicker.describe(display));
		if ((display.getFlags() & Display.FLAG_PRESENTATION) == 0) {
			// The system turns a Presentation away from this display (always display 0).
			return showActivity(display);
		}
		DuoPresentation p = new DuoPresentation(activity, display, settings, mods, this);
		PresentationShown s = new PresentationShown(p);
		p.setOnDismissListener(dialog -> {
			// Also fires when the system dismisses us (display removed).
			if (shown == s) {
				shown = null;
				if (started) {
					scheduleRefresh(REFRESH_DEBOUNCE_MS);
				}
			}
		});
		try {
			p.show();
		} catch (WindowManager.InvalidDisplayException | WindowManager.BadTokenException e) {
			Log.w(TAG, "Display " + display.getDisplayId() + " refused the second screen: " + e);
			return false;
		}
		shown = s;
		if (paused) {
			s.onHostPause();
		}
		return true;
	}

	private boolean showActivity(Display display) {
		if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
			// No way to pick the display.
			return false;
		}
		if (activityRestores > MAX_ACTIVITY_RESTORES) {
			return false;
		}
		ActivityShown s = new ActivityShown(display.getDisplayId());
		try {
			Intent intent = new Intent(activity, DuoScreenActivity.class);
			intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_NO_ANIMATION);
			ActivityOptions options = ActivityOptions.makeBasic();
			options.setLaunchDisplayId(display.getDisplayId());
			activity.startActivity(intent, options.toBundle());
		} catch (RuntimeException e) {
			// SecurityException if the system won't launch on that display.
			Log.w(TAG, "Couldn't start the second screen on display " + display.getDisplayId() + ": " + e);
			return false;
		}
		shown = s;
		handler.removeCallbacks(activityTimeoutRunnable);
		handler.postDelayed(activityTimeoutRunnable, ACTIVITY_START_TIMEOUT_MS);
		return true;
	}

	// The launch went nowhere: try another display.
	private final Runnable activityTimeoutRunnable = () -> {
		if (shown instanceof ActivityShown && ((ActivityShown)shown).activity == null) {
			Log.w(TAG, "The second screen didn't start on display " + shown.displayId());
			failedDisplays.add(shown.displayId());
			shown = null;
			refresh();
		}
	};

	// From DuoScreenActivity.onCreate. The screen to show, or null if we didn't ask for that activity.
	static DuoScreen attachScreenActivity(DuoScreenActivity screenActivity) {
		DuoManager m = active;
		if (m == null || !(m.shown instanceof ActivityShown)) {
			return null;
		}
		ActivityShown s = (ActivityShown)m.shown;
		if (s.activity != null) {
			return null;
		}
		m.handler.removeCallbacks(m.activityTimeoutRunnable);
		s.activity = screenActivity;
		s.screen = new DuoScreen(screenActivity, m.settings, m.mods, m);
		if (m.paused) {
			s.screen.onHostPause();
		}
		return s.screen;
	}

	// The game's activity, for DuoScreenActivity to pass the gamepad on to. Null when it isn't started.
	static Activity gameActivity() {
		DuoManager m = active;
		return m != null ? m.activity : null;
	}

	// From DuoScreenActivity.onDestroy.
	static void screenActivityGone(DuoScreenActivity screenActivity, boolean closedByManager) {
		DuoManager m = active;
		if (m == null || !(m.shown instanceof ActivityShown) || ((ActivityShown)m.shown).activity != screenActivity) {
			return;
		}
		m.shown = null;
		if (!closedByManager && m.started) {
			// Covered by Home or another app: put it back, a few times.
			m.activityRestores++;
			m.scheduleRefresh(1000);
		}
	}

	private void dismiss() {
		if (shown == null) {
			return;
		}
		Shown s = shown;
		shown = null;
		s.close();
	}
}
