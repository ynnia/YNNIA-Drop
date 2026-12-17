# YNNIA Drop

- `py/core.py` engine driver (yt-dlp) · `java/` Android layer · `assets/ui/index.html` interface
- Build: `LIB=<youtubedl-android checkout> WHL=<folder with yt-dlp + yt-dlp-ejs wheels> VER=1.1 CODE=2 ./build.sh`
- Debian/Ubuntu packages: `aapt apksigner zipalign dalvik-exchange android-sdk-platform-23 libandroid-23-java python3.12`
- Keep `ynnia-drop.keystore`: updates install over the old version only when signed with the same key.

Runtime binaries come from [youtubedl-android](https://github.com/yausername/youtubedl-android) (GPL-3.0), so a distributed build is GPL-3.0.
