package com.godot.game;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Application;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.util.Log;
import android.view.Gravity;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONObject;

import java.io.DataInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.Set;

/**
 * PortHub's entry point for StS2 Mobile. PortHub copies the PC game to Internal storage/PortHub/Slay the Spire 2;
 * this imports it from there by itself (after asking once for All files access), so there is no "Import game zip"
 * step, then opens the launcher, which goes straight into the game.
 *
 * On first start it also: finishes the welcome wizard with its own default presets, sets "Launch Game directly"
 * (unless the player already chose), turns off the launcher's notice about its own updates (they can't install over
 * this build; PortHub updates it), and lets the launcher pick the compatibility pack it would recommend. A newer game
 * copied by PortHub is imported on the next start; the older one stays in the launcher's list of versions.
 *
 * Mods in PortHub's folder ([MODS_DIR], switched off: the folder next to it) are copied into the launcher's on every
 * start, so PortHub's settings can list them and switch them. The bundled Disclaimer Fit mod (keeps the Early Access
 * notice inside its panel on phone screens) waits there switched off: with any mod, the game first warns about mods
 * and asks to be restarted. Mods added in the launcher itself stay its own.
 * Everything else is the unchanged upstream launcher.
 *
 * It calls the launcher through reflection, so it compiles against android.jar alone. Any step that fails falls
 * back to the stock behaviour: the player can still import or set things up by hand.
 */
public class PortHubStart extends Activity {
	private static final String TAG = "PortHubStart";
	private static final String GAME_DIR = "PortHub/Slay the Spire 2";
	private static final String PREFS = "porthub";
	private static final String LAUNCHER = "com.godot.game.GameSettingsActivity";
	private static final String LAUNCHER_PREFS = "sts2_extra_settings";
	private static final String MODS_DIR = "Mods";
	private static final String MODS_OFF_DIR = "Mods (off)";
	private static final String BUNDLED_MOD = "PortHubDisclaimerFit";
	/** How long after this opened the launcher a turned screen may still continue the launch. */
	private static final long LAUNCH_WINDOW_MS = 60_000;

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
		boolean worthImporting = portHubDir().isDirectory() && !prefs().getBoolean("declined", false)
			&& (!payloadReady() || newerGameCopied());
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

	/** Whether PortHub has copied another version of the game since the last import. */
	private boolean newerGameCopied() {
		if (!canReadShared()) return false;
		String copied = releaseInfo(portHubDir());
		if (copied == null) return false;
		String imported = prefs().getString("imported_release", null);
		if (imported == null) {
			// Imported by a build that didn't note it: the game the launcher has selected is that one.
			try {
				Object profiles = launcherObject("LaunchProfileManager");
				imported = releaseInfo((File) profiles.getClass().getMethod("getSelectedGameDir").invoke(profiles));
			} catch (Throwable t) {
				Log.w(TAG, "couldn't read the imported version", t);
			}
		}
		return imported != null && !imported.equals(copied);
	}

	private static String releaseInfo(File gameDir) {
		File file = new File(gameDir, "release_info.json");
		if (!file.isFile() || file.length() > 1 << 16) return null;
		byte[] data = new byte[(int) file.length()];
		try (DataInputStream in = new DataInputStream(new FileInputStream(file))) {
			in.readFully(data);
			return new String(data, StandardCharsets.UTF_8).trim();
		} catch (IOException e) {
			return null;
		}
	}

	private static boolean canReadShared() {
		return Build.VERSION.SDK_INT < Build.VERSION_CODES.R || Environment.isExternalStorageManager();
	}

	private Object launcherObject(String name) throws Exception {
		return Class.forName("com.godot.game." + name).getConstructor(android.content.Context.class).newInstance(this);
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
		String release = releaseInfo(source);
		if (!new File(source, "SlayTheSpire2.pck").isFile()) throw new IOException("SlayTheSpire2.pck isn't in " + source);
		if (payloadReady()) keepSaves();
		long total = size(source) - size(new File(source, MODS_DIR)) - size(new File(source, MODS_OFF_DIR));
		File staging = new File(new File(getFilesDir(), "payload_import"), "porthub-" + System.currentTimeMillis());
		long[] copied = {0};
		copyDir(source, staging, total, copied);

		// With the packs in place, the import itself picks the one that fits this version of the game.
		try {
			Object packs = launcherObject("CompatPackManager");
			packs.getClass().getMethod("installBundledCompatPacks").invoke(packs);
		} catch (Throwable t) {
			Log.w(TAG, "compatibility packs left to the launcher", t);
		}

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
		if (release != null) prefs().edit().putString("imported_release", release).apply();
		progress(100, "Done");
	}

	/**
	 * Has the launcher copy the saves before another version of the game takes over: a run saved in a beta is dropped by the
	 * stable version. The player puts them back in the launcher's settings, local save snapshots. Without the copy the import stops,
	 * and the version that's there stays in use.
	 */
	private void keepSaves() throws IOException {
		progress(0, "Copying your saves…");
		try {
			Object snapshots = launcherObject("LocalSaveSnapshotManager");
			Object made = snapshots.getClass().getMethod("createAutomaticSnapshot", String.class).invoke(snapshots, "before-version-change");
			Log.i(TAG, made == null ? "no saves to copy before the version change" : "saves copied before the version change");
		} catch (Exception e) {
			Throwable cause = e instanceof java.lang.reflect.InvocationTargetException && e.getCause() != null ? e.getCause() : e;
			throw new IOException("your saves couldn't be copied first (" + cause.getMessage() + ")", e);
		}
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
			if (from.equals(portHubDir()) && (k.getName().equals(MODS_DIR) || k.getName().equals(MODS_OFF_DIR))) continue;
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

	/** Welcome defaults and direct launch on the first start, mods on every start. Runs off the main thread, then [next]. */
	private void runFirstStartSetup(Runnable next) {
		new Thread(() -> {
			SharedPreferences launcher = getSharedPreferences(LAUNCHER_PREFS, MODE_PRIVATE);
			try {
				Object repo = launcherObject("ExtraSettingsRepository");
				Class<?> repoClass = repo.getClass();
				if (!prefs().getBoolean("setup_done", false)) {
					try { repoClass.getMethod("ensureAppDirectories").invoke(repo); } catch (NoSuchMethodException ignored) { }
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
					prefs().edit().putBoolean("setup_done", true).apply();
				}
				if (!prefs().getBoolean("update_notice_off", false)) {
					// Once: the player can turn it back on in the launcher's settings.
					launcher.edit().putBoolean("update_check_enabled", false).apply();
					prefs().edit().putBoolean("update_notice_off", true).apply();
				}
				syncMods((File) repoClass.getMethod("getModsRootDir").invoke(repo));
			} catch (Throwable t) {
				Log.w(TAG, "start setup skipped", t);
			}
			try {
				pickCompatPack();
			} catch (Throwable t) {
				Log.w(TAG, "compatibility pack left to the launcher", t);
			}
			main.post(next);
		}, "porthub-setup").start();
	}

	/**
	 * A game imported before the launcher had unpacked its compatibility packs has none selected, and the launcher then
	 * asks. This selects the one it recommends; one that isn't made for this version of the game is still its question.
	 */
	private void pickCompatPack() throws Exception {
		Object profiles = launcherObject("LaunchProfileManager");
		Object profile = profiles.getClass().getMethod("getSelectedProfile").invoke(profiles);
		if (profile == null || !"".equals(profile.getClass().getField("compatPackId").get(profile))) return;
		Object payload = profile.getClass().getField("payload").get(profile);
		if (payload == null) return;
		Object manifest = payload.getClass().getField("manifest").get(payload);
		Object packs = launcherObject("CompatPackManager");
		packs.getClass().getMethod("installBundledCompatPacks").invoke(packs);
		Object best = packs.getClass().getMethod("findBestMatch", JSONObject.class).invoke(packs, manifest);
		if (best == null || (Boolean) packs.getClass().getMethod("isOfflineBootstrapPack", best.getClass()).invoke(packs, best)) return;
		profiles.getClass().getMethod("setSelectedProfileCompatPack", String.class, String.class, String.class).invoke(
			profiles, best.getClass().getField("packId").get(best), best.getClass().getField("targetId").get(best), "auto");
	}

	/** Makes the launcher's mods folder match PortHub's, for the mods that came from there. */
	private void syncMods(File modsRoot) throws IOException {
		if (modsRoot == null) return;
		if (!portHubDir().isDirectory() || !canReadShared()) {
			return;
		}
		File on = new File(portHubDir(), MODS_DIR);
		File off = new File(portHubDir(), MODS_OFF_DIR);
		Set<String> ours = new HashSet<>(prefs().getStringSet("synced_mods", new HashSet<>()));
		if (!prefs().getBoolean("mod_shared", false)) {
			// A build that put it straight into the launcher's folder has had the game's question already.
			boolean had = new File(modsRoot, BUNDLED_MOD).exists();
			if (!new File(on, BUNDLED_MOD).exists() && !new File(off, BUNDLED_MOD).exists()) installBundledMod(new File(had ? on : off, BUNDLED_MOD));
			prefs().edit().putBoolean("mod_shared", true).apply();
		}
		File[] wanted = on.listFiles(f -> f.isDirectory() && !f.getName().startsWith("."));
		Set<String> present = new HashSet<>();
		if (wanted != null) for (File mod : wanted) {
			String id = mod.getName();
			File target = new File(modsRoot, id);
			if (ours.contains(id) && !target.exists()) {
				// Deleted in the launcher: switched off here, where it can be switched on again.
				if (off.isDirectory() || off.mkdirs()) mod.renameTo(new File(off, id));
				continue;
			}
			mirror(mod, target);
			present.add(id);
		}
		for (String id : ours) if (!present.contains(id)) delete(new File(modsRoot, id));
		prefs().edit().putStringSet("synced_mods", present).apply();
	}

	/** Copies what's new or changed; a config file the game changed goes the other way. */
	private void mirror(File from, File to) throws IOException {
		if (!to.isDirectory() && !to.mkdirs()) throw new IOException("can't create " + to);
		File[] kids = from.listFiles();
		if (kids == null) return;
		for (File k : kids) {
			File out = new File(to, k.getName());
			if (k.isDirectory()) mirror(k, out);
			else if (!out.isFile()) copyFile(k, out);
			else if (k.getName().equals("config.json") && out.lastModified() > k.lastModified()) copyFile(out, k);
			else if (out.length() != k.length() || out.lastModified() < k.lastModified()) copyFile(k, out);
		}
	}

	private static void copyFile(File from, File to) throws IOException {
		try (InputStream in = new FileInputStream(from)) {
			write(in, to);
		}
		to.setLastModified(from.lastModified());
	}

	private static void write(InputStream in, File to) throws IOException {
		try (OutputStream out = new FileOutputStream(to)) {
			byte[] buf = new byte[1 << 16];
			int n;
			while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
		}
	}

	private static void delete(File f) {
		File[] kids = f.listFiles();
		if (kids != null) for (File k : kids) delete(k);
		f.delete();
	}

	private void installBundledMod(File dir) throws IOException {
		if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException("can't create " + dir);
		for (String name : new String[]{BUNDLED_MOD + ".dll", BUNDLED_MOD + ".json"}) {
			try (InputStream in = getAssets().open("porthub/" + BUNDLED_MOD + "/" + name)) {
				write(in, new File(dir, name));
			}
		}
	}

	/** The upstream launcher, opened as if from the home screen so "Launch Game directly" applies. */
	private void openLauncher() {
		keepLaunchThroughRotation(getApplication());
		Intent intent = new Intent(Intent.ACTION_MAIN);
		intent.addCategory(Intent.CATEGORY_LAUNCHER);
		intent.setClassName(this, LAUNCHER);
		intent.addFlags(Intent.FLAG_ACTIVITY_NO_ANIMATION);
		startActivity(intent);
		finish();
		overridePendingTransition(0, 0);
	}

	/**
	 * The launcher only starts the game from its first instance. When the screen turns as it opens (a handheld that was
	 * showing a landscape app), Android makes a second one, which would sit at its menu: this passes the launch on.
	 */
	private static void keepLaunchThroughRotation(Application app) {
		if (!"game".equals(app.getSharedPreferences(LAUNCHER_PREFS, MODE_PRIVATE).getString("launcher_startup_behavior", ""))) return;
		long until = SystemClock.elapsedRealtime() + LAUNCH_WINDOW_MS;
		app.registerActivityLifecycleCallbacks(new Application.ActivityLifecycleCallbacks() {
			private boolean waiting;

			@Override public void onActivityCreated(Activity activity, Bundle state) {
				String name = activity.getClass().getName();
				if (name.equals(PortHubStart.class.getName())) return;
				if (!name.equals(LAUNCHER) || SystemClock.elapsedRealtime() > until) {
					app.unregisterActivityLifecycleCallbacks(this); // the game, or too late
					return;
				}
				if (state == null || !waiting) return;
				try {
					Field pending = activity.getClass().getDeclaredField("pendingLauncherDirectLaunch");
					pending.setAccessible(true);
					pending.setBoolean(activity, true);
				} catch (Throwable t) {
					Log.w(TAG, "direct launch left to the launcher", t);
				}
			}

			@Override public void onActivityDestroyed(Activity activity) {
				if (!activity.getClass().getName().equals(LAUNCHER)) return;
				// Started or given up already: then turning the screen must not start the game again.
				waiting = activity.isChangingConfigurations() && (flag(activity, "pendingLauncherDirectLaunch") || !flag(activity, "directoriesReady"));
			}

			private boolean flag(Activity activity, String name) {
				try {
					Field field = activity.getClass().getDeclaredField(name);
					field.setAccessible(true);
					return field.getBoolean(activity);
				} catch (Throwable t) {
					return false;
				}
			}

			@Override public void onActivityStarted(Activity activity) { }
			@Override public void onActivityResumed(Activity activity) { }
			@Override public void onActivityPaused(Activity activity) { }
			@Override public void onActivityStopped(Activity activity) { }
			@Override public void onActivitySaveInstanceState(Activity activity, Bundle state) { }
		});
	}
}
