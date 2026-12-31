<img src="pc/icons/icon.png" width="88" alt="">

# Wax

A photorealistic turntable for your TV and your PC. It shows what you are playing on Spotify, on any device: the cover leans against the wall, the record turns, the needle follows the song across the real grooves of the album, and a candle really lights the room.

![The twelve moods](docs/moods.jpg)

Runs on Fire TV and Android TV (Android 7 or later, OpenGL ES 3, ASTC textures), and on Windows 10 and 11. The shaders are the same. It asks for your language, Italian or English, the first time.

## Install

**On a PC:** [`windows/Wax-setup.exe`](windows/Wax-setup.exe?raw=true) installs it for you alone, without administrator rights, with an entry in the Start menu and an uninstaller. Or take [`windows/Wax.exe`](windows/Wax.exe?raw=true), the whole program in one file: copy it where you like and open it. They are not signed yet, so Windows may warn you the first time. Wax uses Microsoft Edge WebView2, which Windows normally has already; the installer fetches it from Microsoft if it is missing.

Wax can also stay off the taskbar: with **Where Wax lives: Only an icon by the clock**, under Screen, closing the window hides it, a click on the little record brings it back, and a right click pauses the music or quits.

On a modest PC choose **Sharpness: Light, 720p**, under Screen: on the PC it was measured on, the graphics card works at 2% instead of 9%, with 140 MB of video memory instead of 234.

![Wax on Windows](docs/pc.jpg)

**On a TV:** [`apk/wax.apk`](apk/wax.apk?raw=true) is ready to use: nothing to build. Turn on ADB debugging on the TV (Settings > My Fire TV > Developer options), then from a PC with [adb](https://developer.android.com/tools/releases/platform-tools):

```
adb connect <tv address>:5555
adb -s <tv address>:5555 install -r apk/wax.apk
```

Updates install over it only if they are signed with the same key: an APK you build yourself has its own, so remove this one first.

## What you can change, from the remote

- **Scene:** twelve complete moods, from an August sunset to a jazz club, plus your own; four views, one of them on pure black for OLED screens
- **Lights:** candle, spotlight, wall light in the colours of the cover, lamp, window that follows the clock
- **Weather outside:** rain, storm, wind or snow, seen in the light of the window and heard, with their own volume; white, pink or brown noise
- **Materials:** turntable, metal, wall, shelf, wax
- **Record:** speed, song title painted on the wall, clock (large on the wall or small at the top), finish
- **Screen:** OLED care, brightness, sleep, sharpness, frame rate (not on a stick, which stays at 30), language

| Remote | Keyboard | |
|---|---|---|
| Down | ↓ or M | what you can change |
| Up | ↑ or T | the timer |
| Centre | Enter | pause; held down, weather sounds off and on: the music goes on |
| Left, right | ← → | previous and next song |
| Back | Esc | close |
| | F or F11 | full screen |

On a PC the mouse works too: move it and the buttons appear.

## The timer

The candle is the clock: it burns down in the time you choose, from 10 minutes to 2 hours, and goes out at the end. Then a bell rings, the music pauses, or the screen goes dark while the sound of the rain goes on. How long is left can stay in the corner, always or for the last five minutes.

![The timer on a TV](docs/timer-tv.jpg)

## Connect Spotify

Wax uses the Spotify Web API with the Client ID of **your own** Spotify app. None is included. Skipping and pausing need Premium.

1. Create an app at <https://developer.spotify.com/dashboard> with the redirect URI `http://127.0.0.1:8888/callback`.
2. On the TV, open the menu, go to **Spotify** and press the centre. Point your phone at the code: the page that opens takes your Client ID and leads you through the login. The phone must be on the same network.

Spotify sends the login back only to `https` or to `127.0.0.1`, which on a phone leads nowhere: the page asks you to copy that last address and paste it. The TV serves the page only while the code is on screen, behind a one-time code, and closes it after 15 minutes or 30 wrong guesses. The address is useless without the verifier, which stays on the TV, as do the tokens.

From a PC with adb it also works with `python collega-spotify.py --device <tv address>:5555`.

On a PC, press **Collega Spotify**: the login opens in your browser and comes back by itself.

Spotify cannot call an app when the song changes, so Wax asks every two seconds, and it learns the next song in advance: at the end of a song, or when you skip from the remote, the new cover is already there. If Spotify asks for calm, it slows down.

Until then, it plays four invented records.

## How it works

Blender's Cycles renders each light of each view **on its own**, in linear light. The app adds them up on the GPU, each with its own colour and strength, so every light can change live and still look rendered. The candle is rendered with the flame in three positions, and a small simulation moves between them: that is why the shadows move. It is also rendered at five heights, for the timer. Rain is the pattern that running water throws on a wall, computed by `render/rain.py`. Only the arm, the flame and the turning of the record are drawn live.

A Fire TV Stick (3rd gen) draws it at 30 frames a second, 720 lines (630 from close by), enlarged by the TV; faster devices use 1080. What does not flicker is added up once and kept, slow changes are spread over a few frames, and the film response is read from a small cube of colours. To see the time of each step: `adb shell setprop log.tag.Wax DEBUG`, open the app again, then `adb logcat -s Wax`.

| Folder | What is in it |
|---|---|
| `render/` | the scene, the bake and the encoder (Blender 5.3, Python with NumPy and Pillow, astcenc) |
| `shaders/` | GLSL ES 3.00, shared by the app and the preview |
| `web/` | the page: what the PC program shows, and the preview in a browser; and `options.json` with everything that can be customised |
| `android/` | the app: plain Java, no libraries, no Gradle |
| `pc/` | the program for Windows: a window around `web/`, in Rust with Tauri |
| `apk/`, `windows/` | the apps, already built |
| `.github/workflows/` | the same Windows build on GitHub, for releases |

## Build

```
python render/fetch_assets.py <assets>
blender -b --factory-startup -P render/bake.py -- <assets> <bake> room 2048 224      (then close, top, dark)
blender -b --factory-startup -P render/candle.py -- <assets> <burn> room 2048 224     (the same: the candle burning down)
python render/sounds.py web/sounds <thunder recordings>                             (only to change the sounds; needs SciPy and ffmpeg)
python render/encode.py <bake> web/plates --burn <burn> --android android/assets --astcenc <astcenc>
python render/rain.py web/rain.png                                                  (only to change the rain)
python render/icon.py pc/icons android/res/drawable/icon.png                        (only to change the logo)
android\build.ps1 -Sdk <folder with jdk\ and android\>
pc\build.ps1 -Installer
```

For the preview, run `python anteprima.py` here and open <http://localhost:8123/web/>. The keys are the ones above.

## Privacy

Wax has no server, no accounts of its own and no statistics. It talks only to Spotify, once you connect it: to know what is playing, to fetch covers and to send your pause and skip. The permission Spotify gives stays on your device, and disconnecting removes it.

## Licences

Code: MIT. Textures and the plant: [Poly Haven](https://polyhaven.com), CC0. Typeface: [Archivo](https://github.com/Omnibus-Type/Archivo), SIL Open Font License (`web/fonts/OFL.txt`). Thunder: "Thunderstorm after hot summer day, 17 minutes" by stephan (PDSounds), public domain, from [Wikimedia Commons](https://commons.wikimedia.org/wiki/File:Thunderstorm_after_hot_summer_day_17_minutes_02_of_04.ogg). Rain, wind, snow and noises are generated by `render/sounds.py`.

Not affiliated with Spotify. Covers and song data come from Spotify and belong to their owners; read Spotify's [developer policy](https://developer.spotify.com/policy) before you distribute a build.
