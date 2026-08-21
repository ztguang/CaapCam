# CAAP Capture Advice (Android)

After each capture the phone immediately shows **one next-shot action that is currently feasible**. Both the MobileNetV3-Small model and the EXIF hard mask run on device; photos are never uploaded.

## One-time setup

1. Install [Android Studio](https://developer.android.com/studio) (Standard).
2. Connect the phone with a USB cable and enable **USB debugging**.
3. Android Studio → **Open** → this folder:
   `CaapCam`
4. Wait for Gradle sync (first time may take 5–15 minutes).
5. Select the phone in the device bar → tap the green **Run**.
6. Grant camera permission and tap **Capture**.

The result screen shows:
- an English action (Raise exposure / Lower ISO / Hold still / HDR / Reset white balance / No retake)
- current ISO and shutter
- whether an unconstrained prediction was blocked as illegal

Tap **Shoot again** to return to the viewfinder.

## Notes

- The system camera writes ISO/shutter into the JPEG. If EXIF is empty, a suggestion is still produced, but the “scene already bright” style rules lose one clause.
- This app **does not change ISO automatically** (Camera2 vendor limits). It tells you which setting to change on the next shot.
- The model is about 6 MB and works fully offline.
