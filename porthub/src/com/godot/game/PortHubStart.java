package com.godot.game;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.util.Log;
import android.view.Gravity;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;

/**
 * PortHub's entry point for StS2 Mobile. PortHub copies the PC game to Internal storage/PortHub/Slay the Spire 2;
 * this imports it from there by itself (after asking once for All files access), so there is no "Import game zip"
 * step, then opens the launcher, which goes straight into the game.
 *
 * On first start it also: finishes the welcome wizard with its own default presets, sets "Launch Game directly"
 * (unless the player already chose), and installs the bundled Disclaimer Fit mod (keeps the Early Access notice
 * inside its panel on phone screens). Everything else is the unchanged upstream launcher.
 *
 * It calls the launcher through reflection, so it compiles against android.jar alone. Any step that fails falls
 * back to the stock behaviour: the player can still import or set things up by hand.
 */
public class PortHubStart extends Activity {
	private static final String TAG = "PortHubStart";
	private static final String GAME_DIR = "PortHub/Slay the Spire 2";
	private static final String PREFS = "porthub";
	private static final String LAUNCHER_PREFS = "sts2_extra_settings";

	private boolean askedForAccess;
	private boolean importing;
	private TextView status;
	private ProgressBar bar;
	private final Handler main = new Handler(Looper.getMainLooper());

	private static File portHubDir() {
		return new File(Environment.getExternalStorageDirectory(), GAME_DIR);
	}

	@Override
	protected void onCreate(Bundle savedInstanceState) {
		super.onCreate(savedInstanceState);
		decide();
	}

	@Override
	protected void onResume() {
		super.onResume();
		if (askedForAccess) {
			askedForAccess = false;
			decide();
		}
	}

	private SharedPreferences prefs() {
		return getSharedPreferences(PREFS, MODE_PRIVATE);
	}

	private void decide() {
		if (importing) return;
		boolean worthImporting = portHubDir().isDirectory() && !prefs().getBoolean("declined", false) && !payloadReady();
		if (!worthImporting) {
			runFirstStartSetup(this::openLauncher);
			return;
		}
		if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && !Environment.isExternalStorageManager()) {
			new AlertDialog.Builder(this)
				.setTitle("Use the game PortHub copied?")
				.setMessage("PortHub copied Slay the Spire 2 to Internal storage/" + GAME_DIR + ". To import it from there, "
					+ "switch on \"All files access\" for this app on the next screen, then come back.")
				.setCancelable(false)
				.setPositiveButton("Open settings", (d, w) -> {
					askedForAccess = true;
					startActivity(new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:" + getPackageName())));
				})
				.setNegativeButton("Import it myself", (d, w) -> {
					prefs().edit().putBoolean("declined", true).apply();
					runFirstStartSetup(this::openLauncher);
				})
				.show();
			return;
		}
		startImport();
	}

	private boolean payloadReady() {
		try {
			Object manager = Class.forName("com.godot.game.PayloadManager").getConstructor(android.content.Context.class).newInstance(this);
			return (Boolean) manager.getClass().getMethod("hasReadyPayload").invoke(manager);
		} catch (Throwable t) {
			Log.w(TAG, "couldn't check the imported game", t);
			return true; // can't tell: leave it to the launcher
		}
	}

	private void showProgress(String text) {
		LinearLayout layout = new LinearLayout(this);
		layout.setOrientation(LinearLayout.VERTICAL);
		layout.setGravity(Gravity.CENTER);
		int pad = (int) (32 * getResources().getDisplayMetrics().density);
		layout.setPadding(pad, pad, pad, pad);
		status = new TextView(this);
		status.setText(text);
		status.setTextSize(18f);
		status.setGravity(Gravity.CENTER);
		bar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
		bar.setMax(100);
		layout.addView(status);
		layout.addView(bar, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
		setContentView(layout);
	}

	private void progress(int percent, String text) {
		main.post(() -> {
			if (bar != null) bar.setProgress(percent);
			if (status != null && text != null) status.setText(text);
		});
	}

	private void startImport() {
		importing = true;
		showProgress("Importing Slay the Spire 2 from PortHub…");
		new Thread(() -> {
			String error = null;
			try {
				importFromPortHub();
			} catch (Throwable t) {
				Log.e(TAG, "import failed", t);
				Throwable cause = t instanceof java.lang.reflect.InvocationTargetException && t.getCause() != null ? t.getCause() : t;
				error = cause.getMessage() != null ? cause.getMessage() : cause.toString();
			}
			String failed = error;
			main.post(() -> {
				importing = false;
				if (failed != null) {
					Toast.makeText(this, "Couldn't import from PortHub: " + failed + ". You can import the game in the launcher.", Toast.LENGTH_LONG).show();
				}
				runFirstStartSetup(this::openLauncher);
			});
		}, "porthub-import").start();
	}

	/** Copies the game into the launcher's own import folder (same storage, so it can move it into place), then imports it. */
	private void importFromPortHub() throws Exception {
		File source = portHubDir();
		if (!new File(source, "SlayTheSpire2.pck").isFile()) throw new IOException("SlayTheSpire2.pck isn't in " + source);
		long total = size(source);
		File staging = new File(new File(getFilesDir(), "payload_import"), "porthub-" + System.currentTimeMillis());
		long[] copied = {0};
		copyDir(source, staging, total, copied);

		Class<?> managerClass = Class.forName("com.godot.game.PayloadManager");
		Object manager = managerClass.getConstructor(android.content.Context.class).newInstance(this);
		Class<?> sourceInfo = Class.forName("com.godot.game.PayloadManager$SourceInfo");
		Object info = sourceInfo.getConstructor(String.class, String.class, long.class, String.class)
			.newInstance("directory", "PortHub: " + GAME_DIR, total, "");
		Class<?> listenerClass = Class.forName("com.godot.game.PayloadManager$ProgressListener");
		Object listener = Proxy.newProxyInstance(getClassLoader(), new Class<?>[]{listenerClass}, (proxy, method, args) -> {
			if ("onProgress".equals(method.getName()) && args != null && args.length == 2) {
				int percent = (Integer) args[0];
				progress(70 + percent * 30 / 100, "Preparing the game…");
			}
			return null;
		});
		Class<?> controlClass = Class.forName("com.godot.game.PayloadManager$ImportControl");
		Method importDir = managerClass.getMethod("importPayloadDirectory", File.class, sourceInfo, listenerClass, controlClass);
		progress(70, "Preparing the game…");
		Object result = importDir.invoke(manager, staging, info, listener, null);
		boolean ready = result != null && result.getClass().getField("ready").getBoolean(result);
		if (!ready) {
			String message = result == null ? null : (String) result.getClass().getField("message").get(result);
			throw new IOException(message != null ? message : "the launcher didn't accept the game files");
		}
		progress(100, "Done");
	}

	private long size(File f) {
		if (f.isFile()) return f.length();
		long n = 0;
		File[] kids = f.listFiles();
		if (kids != null) for (File k : kids) n += size(k);
		return n;
	}

	private void copyDir(File from, File to, long total, long[] copied) throws IOException {
		if (!to.isDirectory() && !to.mkdirs()) throw new IOException("can't create " + to);
		File[] kids = from.listFiles();
		if (kids == null) return;
		byte[] buf = new byte[1 << 20];
		for (File k : kids) {
			File out = new File(to, k.getName());
			if (k.isDirectory()) {
				copyDir(k, out, total, copied);
				continue;
			}
			try (InputStream in = new FileInputStream(k); OutputStream os = new FileOutputStream(out)) {
				int n;
				while ((n = in.read(buf)) > 0) {
					os.write(buf, 0, n);
					copied[0] += n;
					if (total > 0) progress((int) (copied[0] * 70 / total), "Copying the game from PortHub…");
				}
			}
		}
	}

	/** First start only: welcome defaults, direct launch, bundled mod. Runs off the main thread, then [next]. */
	private void runFirstStartSetup(Runnable next) {
		if (prefs().getBoolean("setup_done", false)) {
			next.run();
			return;
		}
		new Thread(() -> {
			boolean ok = true;
			try {
				Class<?> repoClass = Class.forName("com.godot.game.ExtraSettingsRepository");
				Object repo = repoClass.getConstructor(android.content.Context.class).newInstance(this);
				try { repoClass.getMethod("ensureAppDirectories").invoke(repo); } catch (NoSuchMethodException ignored) { }

				SharedPreferences launcher = getSharedPreferences(LAUNCHER_PREFS, MODE_PRIVATE);
				if (!launcher.getBoolean("first_run_setup_completed", false)) {
					// What the welcome wizard applies when you tap Next through it.
					repoClass.getMethod("applyGraphicsPreset", String.class).invoke(repo, (String) repoClass.getField("GRAPHICS_PRESET_RECOMMENDED").get(null));
					repoClass.getMethod("applyDisplayPreset", String.class).invoke(repo, (String) repoClass.getField("DISPLAY_PRESET_ORIGINAL").get(null));
					repoClass.getMethod("applyOperationPreset", String.class).invoke(repo, (String) repoClass.getField("OPERATION_PRESET_TOUCH").get(null));
					launcher.edit().putBoolean("first_run_setup_completed", true).apply();
				}
				if (!launcher.contains("launcher_startup_behavior")) {
					launcher.edit().putString("launcher_startup_behavior", "game").apply();
				}
				File modsRoot = (File) repoClass.getMethod("getModsRootDir").invoke(repo);
				installBundledMod(modsRoot, "PortHubDisclaimerFit", "PortHubDisclaimerFit.dll", "PortHubDisclaimerFit.json");
			} catch (Throwable t) {
				ok = false;
				Log.w(TAG, "first-start setup skipped", t);
			}
			if (ok) prefs().edit().putBoolean("setup_done", true).apply();
			main.post(next);
		}, "porthub-setup").start();
	}

	private void installBundledMod(File modsRoot, String id, String... files) throws IOException {
		if (modsRoot == null) return;
		File dir = new File(modsRoot, id);
		if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException("can't create " + dir);
		for (String name : files) {
			try (InputStream in = getAssets().open("porthub/" + id + "/" + name); OutputStream out = new FileOutputStream(new File(dir, name))) {
				byte[] buf = new byte[1 << 16];
				int n;
				while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
			}
		}
	}

	/** The upstream launcher, opened as if from the home screen so "Launch Game directly" applies. */
	private void openLauncher() {
		Intent intent = new Intent(Intent.ACTION_MAIN);
		intent.addCategory(Intent.CATEGORY_LAUNCHER);
		intent.setClassName(this, "com.godot.game.GameSettingsActivity");
		intent.addFlags(Intent.FLAG_ACTIVITY_NO_ANIMATION);
		startActivity(intent);
		finish();
		overridePendingTransition(0, 0);
	}
}
