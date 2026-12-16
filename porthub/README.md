# StS2 Mobile for PortHub

[PortHub](https://github.com/PepePondo/PortHub) copies Slay the Spire 2 (your own Steam copy) to
`Internal storage/PortHub/Slay the Spire 2`. This build of [StS2 Mobile](https://github.com/ModinMobileSTS/Sts2MobileLauncher)
imports it from there by itself, so there's no "Import game zip" step:

- `src/.../PortHubStart.java`: the launcher icon. Asks once for All files access, copies the game into the
  launcher's import folder and runs its own importer, then starts the game. On first start it also applies the welcome
  wizard's defaults, sets "Launch Game directly" (unless already chosen), selects the compatibility pack the launcher
  would recommend, and turns off the notice about upstream's updates, which can't install over this build. When
  PortHub has copied another version of the game, the next start imports it.
- Mods: folders in `PortHub/Slay the Spire 2/Mods` are copied into the launcher on every start, and those in
  `Mods (off)` are left out, so PortHub's settings can list and switch them.
- `mod/PortHubDisclaimerFit`: keeps the Early Access notice inside its panel on phone screens (source in `mod/src`).
  Switched off at first: with any mod, the game warns about mods and asks to be restarted.
- `patch_decoded.py` / `build.sh`: take the upstream release APK, rename it to `com.megacrit.sts2re.porthub` (so it
  installs next to the original), add the above, and sign it with PortHub's key. No game files are involved.

Built by `.github/workflows/porthub.yml` (manual). Everything else is upstream's work, MIT-licensed.
