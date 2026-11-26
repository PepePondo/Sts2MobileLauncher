# StS2 Mobile for PortHub

[PortHub](https://github.com/PepePondo/PortHub) copies Slay the Spire 2 (your own Steam copy) to
`Internal storage/PortHub/Slay the Spire 2`. This build of [StS2 Mobile](https://github.com/ModinMobileSTS/Sts2MobileLauncher)
imports it from there by itself, so there's no "Import game zip" step:

- `src/.../PortHubStart.java`: the launcher icon. Asks once for All files access, copies the game into the
  launcher's import folder and runs its own importer, then opens the stock launcher. On first start it also applies
  the welcome wizard's defaults, sets "Launch Game directly" (unless already chosen) and installs the mod below.
- `mod/PortHubDisclaimerFit`: keeps the Early Access notice inside its panel on phone screens (source in `mod/src`).
- `patch_decoded.py` / `build.sh`: take the upstream release APK, rename it to `com.megacrit.sts2re.porthub` (so it
  installs next to the original), add the above, and sign it with PortHub's key. No game files are involved.

Built by `.github/workflows/porthub.yml` (manual). Everything else is upstream's work, MIT-licensed.
