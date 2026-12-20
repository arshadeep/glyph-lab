# Glyph Lab

Charging meter and music visualiser for the **Nothing Phone (4a)** Glyph Bar.

- **Charging:** the six lights fill with your battery while you're plugged in. The next one pulses.
- **Music:** the lights move with whatever's playing: Spotify, YouTube, anything. Quiet parts glow soft, drops light the whole bar.
  - **Vibe:** kicks punch the whole bar, the rest shimmers.
  - **Spectrum:** one light per band, bass at the bottom.
  - **Ripple:** a pulse runs up on every kick.
  - **Bar:** a level meter with gravity and a peak dot.
- Music takes over while charging; charging comes back when the music stops.
- Nothing-style UI with a live dot-matrix copy of your lights.

## Install

1. Download `GlyphLab-1.0.apk` from [Releases](../../releases) and open it on your phone.
2. Turn on **Glyph Interface** (Quick Settings → Glyphs).
3. Open Glyph Lab, switch on what you want, and tap **Allow background use**.

**Requirements**
- Phone (4a). Other Nothing phones may work but aren't tested.
- Nothing OS on **Android 16 or newer** works straight away. On older versions, turn on Glyph debug mode from a computer (it lasts 48 hours):
  `adb shell settings put global nt_glyph_interface_debug_enable 1`

**Good to know**
- Music asks for the microphone permission because Android counts reading the phone's own audio output as recording. It never listens to the room.
- After a reboot, open the app once to get music working again (an Android rule for background audio).
- Using Bluetooth earbuds? Raise **Sync delay** until the lights land on the beat.

## Build it yourself

Android Studio, or JDK 17+ with the Android SDK:

```
./gradlew assembleDebug
```

The first build downloads Nothing's Glyph SDK from the [Glyph Developer Kit](https://github.com/Nothing-Developer-Programme/Glyph-Developer-Kit).

## Add your own Glyph feature

Every effect is one class. Extend `GlyphFeature`, then add it to `FeatureRegistry`. Its card, switch, settings and **Try it** button appear in the app by themselves. See `ChargingFeature` for a short example.

- `onStart()` / `onStop()`: watch for whatever you react to.
- `requestLights()` / `releaseLights()`: ask for the lights when you have something to show. Higher `priority()` wins.
- `onLightsGranted(lights)`: draw with `lights.setFrame(int[])`, brightness 0–4000 per light (the Glyph LEDs are white only).

## Credits

- Built with Nothing's [Glyph Developer Kit](https://github.com/Nothing-Developer-Programme/Glyph-Developer-Kit). Not affiliated with Nothing.
- Dot-matrix font: [Doto](https://github.com/oliverlalan/Doto), SIL Open Font License (`DOTO_FONT_LICENSE.txt`).
- App code: MIT License (`LICENSE`).
