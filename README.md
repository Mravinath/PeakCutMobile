# PeakCut Mobile (Zero-Upload 2-3 GB Movie Clipper)

## Features
- **Zero Upload:** Reads 2-3 GB+ movies directly from phone storage.
- **Low-RAM Audio Peak Scan:** Streams only the audio track in tiny chunks (<20MB RAM) to find top exciting/loud moments.
- **Background Service:** Keeps running even if your screen turns off.
- **9:16 Vertical Crop + Hook Text:** Uses hardware-accelerated Jetpack Media3 Transformer (or toggle off for ultra-fast stream-copy).
- **Optional Gemini API Key:** Generates catchy hook titles for each clip.

## How to Build APK (Free on GitHub — No PC Needed)
1. Unzip `PeakCutMobile.zip`.
2. Create a new repository on [GitHub](https://github.com/new) (e.g., `PeakCutMobile`).
3. Upload all files/folders inside `PeakCutMobile/` to the repository (make sure `.github/workflows/build-apk.yml` is included).
4. Go to the **Actions** tab in your GitHub repository.
5. Wait ~5-7 minutes for **Build PeakCutMobile APK** to finish.
6. Download **PeakCutMobile-APK**, unzip it, and install `app-debug.apk` on your Android phone!
