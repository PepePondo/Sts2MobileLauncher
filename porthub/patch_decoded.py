"""Turns an apktool-decoded upstream StS2 Mobile APK into PortHub's build.

  python3 porthub/patch_decoded.py <decoded dir> <version code> <version name>

- Renames the package com.megacrit.sts2re -> com.megacrit.sts2re.porthub (manifest, provider authorities, and the
  few string constants compiled from BuildConfig.APPLICATION_ID), so it installs next to the original app.
- Makes PortHubStart the launcher activity (it imports the game PortHub copied, then opens the stock launcher).
- Adds All files access (to read Internal storage/PortHub/Slay the Spire 2), "(PortHub)" to the app name, and
  PortHub's version code.
Class names are untouched; only these strings change.
"""
import pathlib
import re
import sys

OLD = "com.megacrit.sts2re"
NEW = "com.megacrit.sts2re.porthub"

root = pathlib.Path(sys.argv[1])
version_code, version_name = sys.argv[2], sys.argv[3]


def replace_once(text, old, new, what):
    assert text.count(old) == 1, f"{what}: expected one match, found {text.count(old)}"
    return text.replace(old, new)


# Manifest -------------------------------------------------------------------------------------------------------
manifest = root / "AndroidManifest.xml"
m = manifest.read_text(encoding="utf-8")
assert f'package="{OLD}"' in m, "unexpected package"
# Every OLD that's a whole name or a prefix (OLD.something), never inside another word.
m = re.sub(re.escape(OLD) + r'(?=[".])', NEW, m)
launcher_filter = re.search(
    r'(<activity [^>]*android:name="com\.godot\.game\.GameSettingsActivity"[^>]*>.*?)(\s*<intent-filter>\s*'
    r'<action android:name="android\.intent\.action\.MAIN"/>\s*'
    r'<category android:name="android\.intent\.category\.LAUNCHER"/>\s*</intent-filter>)',
    m, re.S)
assert launcher_filter, "launcher intent-filter not found on GameSettingsActivity"
m = m.replace(launcher_filter.group(2), "", 1)
start = (
    '\n        <activity android:exported="true" android:icon="@mipmap/icon" android:label="@string/godot_project_name_string"'
    ' android:name="com.godot.game.PortHubStart" android:theme="@style/Theme.Sts2ExtraSettings">'
    '\n            <intent-filter>'
    '\n                <action android:name="android.intent.action.MAIN"/>'
    '\n                <category android:name="android.intent.category.LAUNCHER"/>'
    '\n            </intent-filter>'
    '\n        </activity>'
)
m = m.replace(launcher_filter.group(1), start + "\n        " + launcher_filter.group(1).lstrip(), 1)
if "android.permission.MANAGE_EXTERNAL_STORAGE" not in m:
    m = replace_once(m, '    <uses-permission android:name="android.permission.INTERNET"/>',
                     '    <uses-permission android:name="android.permission.INTERNET"/>\n'
                     '    <uses-permission android:name="android.permission.MANAGE_EXTERNAL_STORAGE"/>', "permissions")
manifest.write_text(m, encoding="utf-8")

# Code constants from BuildConfig.APPLICATION_ID -----------------------------------------------------------------
changed = 0
for smali in root.glob("smali*/**/*.smali"):
    s = smali.read_text(encoding="utf-8")
    if f'"{OLD}' not in s:
        continue
    t = re.sub(r'"' + re.escape(OLD) + r'(?=[".])', '"' + NEW, s)
    if t != s:
        smali.write_text(t, encoding="utf-8")
        changed += 1
assert changed > 0, "no package constants found in the code"

# App name -------------------------------------------------------------------------------------------------------
for strings in root.glob("res/values*/strings.xml"):
    s = strings.read_text(encoding="utf-8")
    t = re.sub(r'(<string name="godot_project_name_string">)([^<]*)(</string>)',
               lambda g: g.group(1) + (g.group(2) if g.group(2).endswith("(PortHub)") else g.group(2) + " (PortHub)") + g.group(3), s)
    if t != s:
        strings.write_text(t, encoding="utf-8")

# Private framework references ----------------------------------------------------------------------------------
# The decoded values point at framework resources aapt2 treats as private (Material You colours); the "@*android:"
# form links them the same way the original build did.
for values in root.glob("res/values*/*.xml"):
    s = values.read_text(encoding="utf-8")
    t = re.sub(r'(?<=[">])@android:', "@*android:", s)
    if t != s:
        values.write_text(t, encoding="utf-8")

# Version --------------------------------------------------------------------------------------------------------
yml = root / "apktool.yml"
y = yml.read_text(encoding="utf-8")
if version_code.startswith("+"):
    # "+N": upstream's version code * 1000 + N, so each PortHub build (and each upstream update) installs over the last.
    upstream = int(re.search(r"\n\s*versionCode:\s*'?(\d+)", y).group(1))
    version_code = str(upstream * 1000 + int(version_code[1:]))
if version_name.startswith("+"):
    upstream_name = re.search(r"\n\s*versionName:\s*'?([^'\s]+)", y).group(1)
    version_name = f"{upstream_name}-porthub.{version_name[1:]}"
y = re.sub(r"(\n\s*versionCode:\s*)\S+", r"\g<1>" + version_code, y, count=1)
y = re.sub(r"(\n\s*versionName:\s*)\S+", r"\g<1>" + version_name, y, count=1)
yml.write_text(y, encoding="utf-8")
print(f"patched: package {NEW}, {changed} code files, version {version_code} ({version_name})")
