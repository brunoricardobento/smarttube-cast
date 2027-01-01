# SmartTube Cast

**SmartTube Cast is an unofficial SmartTube fork that lets your phone send videos to screens that can't run
SmartTube: a classic Chromecast, an Android TV without the app, or a DLNA TV (DLNA is new and still being tested).**

> **Unofficial fork.** Not affiliated with [SmartTube](https://github.com/yuliskov/SmartTube) or its author, nor with
> YouTube or Google. It installs next to the official SmartTube and does not replace it. Report problems with this
> version here, not in SmartTube's repository.
>
> *Adds a Cast button to SmartTube: the phone sends the video to a Chromecast (v2 or newer) or an Android TV, H.264 up
> to 1080p60, with a control panel, subtitles, SponsorBlock and per-device quality. APKs on the Releases page
> (arm64-v8a for most phones). MIT licensed.*

## ⬇️ Download

**[Get the latest APK from the Releases page](https://github.com/brunoricardobento/smarttube-cast/releases/latest)**:
`arm64-v8a` for most phones, `universal` if unsure. It installs next to the official SmartTube, and new versions
install over it.

[![Support on Ko-fi](https://ko-fi.com/img/githubbutton_sm.svg)](https://ko-fi.com/brunoricardobento)

SmartTube with a **Cast** button: it downloads the video to a temporary cache, joins video and audio without
decoding, serves the result on the local network and sends it to a Chromecast (v2 or newer) or an Android TV.

It is not a hand-maintained fork: each build starts from the original SmartTube code, adds new files and applies a
**5-line** patch.

## What's here

| Folder | What | Conflicts with SmartTube? |
|---|---|---|
| `castbridge/` | Separate Android module: stream selection, cache, MP4 merging, HTTP server, Cast sending | No (new module) |
| `overlay/` | New files copied into SmartTube: `CastController` (glue to the player), `CastAction` (the button), variant manifests | No (only files SmartTube doesn't have; the script stops if any of them starts to exist) |
| `patches/smarttube-cast.patch` | The 5 lines: include the module, register the controller, put the button in the player | Only if SmartTube changes those lines |
| `scripts/build.sh` | Fetches SmartTube, puts everything together, builds and delivers the APKs | |
| `.github/workflows/build.yml` | Every day: if there is a new SmartTube version, builds and publishes it | |

The patch:

```
settings.gradle         include ':castbridge'
common/build.gradle     api project(':castbridge')
PlaybackPresenter.java  mEventListeners.add(new CastController());
VideoPlayerGlue.java    putAction(new CastAction(context));
                        adapter.add(mActions.get(R.id.action_cast));   (only with Google Play)
```

The script also adds (at the end of `build.gradle`, with no possible conflict) its own application ID, `.cast`, so the
app installs **next to** the official SmartTube instead of replacing it. It adds "Cast" to the app name.

## How it works

1. **Choosing the streams.** From the list of formats SmartTube has already received, it picks the video by the quality
   chosen for the connected device (by default "Chromecast v2": H.264 up to 1080p at 30 fps, or 720p60 for 60 fps
   videos, which on YouTube only come in 720p/1080p at 60; also 720p30, 720p60 or 1080p60) and AAC audio (preferably
   itag 140, in the original language). H.264 only. Without an adaptive pair, it falls back to the low-quality single
   file (itag 18). SABR formats have no direct URL and are left out.
2. **Index.** It downloads only the start of each track (ftyp + moov + sidx: a few KB). The `sidx` says where each
   fragment starts and how long it lasts.
3. **Plan of the merged MP4.** With the two indexes, it computes the final file before downloading any fragment:
   `ftyp`, `moov` with both tracks, a `sidx` for seeking, and the fragments of both tracks interleaved by time. Each
   fragment goes in as is; only a few header bytes change (track number, sequence), never a size. That is why the server
   knows the total size and can answer any byte-range request (seeking forward and back).
4. **Cache.** Fragments are downloaded in chunks to `cache/castbridge/`, up to 90 s ahead of what the TV is reading. A
   TV request that is not cached yet jumps the queue. Above 400 MB, what is already behind the TV goes first.
   When switching videos or stopping casting, the folder is deleted.
5. **Server.** HTTP/1.1 on the phone (port 8090 if it is free), with byte-range requests, keep-alive, CORS and the DLNA
   headers. The URL carries a random token.
6. **Cast.** Opens the standard Chromecast receiver (Default Media Receiver) with the local URL, the title, the channel
   and the thumbnail. While casting, the SmartTube player stays paused and becomes the remote: play and pause, seeking
   and the volume keys. When the video ends on the TV, SmartTube moves on to the next one and sends it too.
7. **Player screen.** Opaque panel (at the bottom in portrait, on the right in landscape) with title, play/pause,
   -10 s / +10 s, like/dislike/channel, HQ (quality list), CC (subtitles on the TV, WebVTT served by the phone; the
   language is remembered) and a progress bar with the TV's position. The volume keys control the TV volume on every
   screen, and on the other screens "Casting · back to the video" appears (the SmartTube player stays stopped during the
   cast, its controls follow the phone). While casting, the phone's video is covered by the thumbnail and by
   "Casting to …"; the local player only syncs its position with the TV's when the controls are visible (and when
   casting stops). On phones and tablets (touchscreen, not TV), the Cast button also appears in the top-right corner,
   and the two rows of buttons shrink their spacing until they fit the screen width; in portrait, the quality and the
   clock to the right of the first row are hidden. All of this is in `CastPlayerUi`, which finds SmartTube's views by
   name; if a future version changes the layout, it simply does not adjust. On the TV, the look does not change.
8. **Background.** While there is a Cast session, a service with the "Casting to …" notification keeps the app serving
   the video with the screen off or in another app (`CastKeepAliveService`, with a partial CPU wake lock). The
   notification shows the title, has "Stop casting" and, when tapped, reopens the player on that video (it opens the
   YouTube link in the app itself). The player's thumbnail also shows what the TV receives (e.g. "On the TV: 1080p30
   H.264 + AAC").
9. **System bars.** On first launch on a phone or tablet, `CastStartupProvider` turns off SmartTube's "Fullscreen mode
   (no system bars)" once, so the Android bar stays visible. Anyone who turns it back on in the settings keeps it on.
   On the TV it leaves it alone.
   It also notices a video sent by **another app** (Share, a YouTube link, or an "external downloader" button set to the
   package `org.smarttube.stable.cast`): once the player has the video, the list of TVs opens by itself; while casting,
   the video goes straight to the TV. Phones and tablets only; a switch in the TV quality menu turns it off. The other
   app sends just the link: neither its queue nor, usually, the position comes along.

10. **DLNA TVs** (`dlna/`). They appear in the same device list as the Chromecasts:
    - **Finding them** (`DlnaFinder`): only while the list is open, an SSDP M-SEARCH goes to the multicast group
      (239.255.255.250:1900) from the phone's Wi-Fi address, every 6 seconds, with a Wi-Fi multicast lock. Each answer's
      description (`LOCATION`) gives the name, the UDN and the AVTransport / RenderingControl / ConnectionManager
      addresses. Only addresses of the local network are accepted, all on the IP that answered; otherwise the whole
      answer is refused.
    - **Remembered TVs:** a TV is remembered (name, UDN, address) once it played a video, or when added by its IP. Each
      is asked directly on every search, in parallel, with 5 seconds to answer: a Samsung can stop answering the search
      while it still answers there. One that does not answer is dimmed at the end of the list; a tap offers "Forget this
      TV". Rows never move while the list is open.
    - **The same TV:** a TV is its UDN, listed once. Its address changes only when nobody answers as that TV at the old
      one. The description is read again, and the UDN checked, before casting to it.
    - **Known limit:** a TV that got another IP *and* does not answer the search cannot be found. Reserve its IP in the
      router.
    - **Add TV by IP** (first entry in the list): a private IPv4; Samsung's description (`http://IP:9197/dmr`) is tried,
      and when it fails the full description address is asked, on the same IP. Remembered TVs can be forgotten there.
    - **The file:** one ordinary MP4, not fragmented (a Samsung Q7F did not start the fragmented one, but played an
      ordinary one). The phone reads only the header of each fragment, which says where every frame is, and builds the
      full index (`moov`) that goes first; the frames are then downloaded as the TV asks for them and copied as they
      are, about a second of sound and a second of video at a time. Nothing is encoded, and only the index is kept in
      memory. The total size is exact, so byte ranges (seeking) work.
    - **Playing:** the file goes under the MIME type the TV lists in GetProtocolInfo.
      SetAVTransportURI (with DIDL-Lite) then Play; pause, Seek (REL_TIME), volume and mute; the state and position are
      asked every second. Stopped near the end: next video. Stopped elsewhere on the TV: "Playback was stopped on the
      TV".
    - **Between videos:** the TV stays on the old video, paused, while the next one is prepared, and the next one is
      opened over it (stopped, a Samsung goes back to its channel). When another video follows, the pause comes about a
      second before the end. A TV that does not take this gets Stop first.
    - **The TV's OK:** while the TV does not start (UPnP error 705, or TRANSITIONING / STOPPED), Play is sent again every
      4 s; after 8 s the phone says to confirm on the TV that this device may play; after 2 minutes it gives up.
    - **Subtitles:** SubRip, in the DIDL-Lite and in Samsung's `CaptionInfo.sec` header. A TV reads them only when it
      opens the video, so changing them opens it again at the same point (the seek is sent once it plays, and again if
      it did not take).
    - **Never stuck:** every request to the TV has a time limit (3 s to connect, 5 s to answer) and runs off the main
      thread; a newer video or a stop drops what an older one still had queued, and Stop is the last thing sent.
      A TV that stops answering for 20 s ends the session.
    - **Diagnostic** (••• on the panel, or the quality list; DLNA only): what the phone asked the TV, the states it went
      through and every request it made to the phone's server, for the last videos, with a Copy button.

**Stopping.** While a device is connecting, or a video is still being prepared, the Cast button opens the device
dialog with "Stop casting", for Chromecasts and DLNA TVs. Casting ended on the TV itself is reported as such.

**Signing.** The APKs are built in release mode and signed with the project's own key, stored only in the repository
secrets (`SIGNING_KEY` = the .p12 file in base64, `KEY_STORE_PASSWORD`, `KEY_PASSWORD`, `ALIAS`). Without those
secrets the build fails on purpose: it never publishes with a shared test key. The key and the password must be kept
outside git (the `signing/` folder is in `.gitignore`); without them, updates cannot be installed over the existing app.

**Quality on the TV** (panel button, which shows the resolution in use, e.g. "1080p60"; or a long press on the Cast
button). The DASH mode switch and four H.264 resolutions, the only ones seen working: 720p30, 720p60,
"1080p30 or 720p60" (Chromecast v2, recommended, in blue) and 1080p60; then "360p H.264", YouTube's own file with image
and sound, which needs the least Wi-Fi. The current one is marked with ✓. The choice is
saved **per Cast device** (by name). On the first cast to a new device it asks once, before sending the video; closing
without choosing keeps the recommended one. Changing it during the cast resends the video from where the TV is. The
diagnostic (what YouTube gave each client) is no longer in any menu: it opens on its own when the TV ends up at 360p.

## Setting up on GitHub

1. Create a repository with these files (branch `main`).
2. **Signing key** (once; keep it safe: without the same key, updates do not install over the existing app), for
   example with Java's `keytool`:
   ```
   keytool -genkeypair -v -keystore smarttube-cast.jks -alias cast -keyalg RSA -keysize 4096 -validity 36500
   ```
   (a PKCS#12 `.p12` also works). Keep it outside git: `signing/`, `*.jks`, `*.p12` are in `.gitignore`.
3. In *Settings → Secrets and variables → Actions*, create:
   - `SIGNING_KEY`: the key file in base64 (`base64 -w0 smarttube-cast.jks`)
   - `KEY_STORE_PASSWORD`, `ALIAS` (`cast`), `KEY_PASSWORD`
4. *Actions → Build SmartTube Cast → Run workflow*. After that it runs by itself every day and publishes each new
   SmartTube version as *release* `st-<version>`.

A push to `main` only builds and tests; with `[publish]` in its last commit message it also replaces the release.

Without the key, the build fails on purpose: it never publishes APKs signed with a shared key.

## When the patch fails

The job opens an *issue* "the patch needs updating". To fix it:

```
SKIP_GRADLE=1 scripts/build.sh latest        # prepares the code in build/SmartTube and shows where it failed
```

Look at what SmartTube changed around the patch lines, put the 5 lines in their new place inside `build/SmartTube` and
regenerate the patch:

```
cd build/SmartTube && git diff -- settings.gradle common/build.gradle \
  common/src/main/java/com/liskovsoft/smartyoutubetv2/common/app/presenters/PlaybackPresenter.java \
  smarttubetv/src/main/java/com/liskovsoft/smartyoutubetv2/tv/ui/playback/other/VideoPlayerGlue.java \
  > ../../patches/smarttube-cast.patch
```

(The patch must stay byte-for-byte identical to SmartTube's files, some of which have CRLF line endings: the
`.gitattributes` stops git from converting it.)

If the build fails in `CastController`, it is because SmartTube changed an interface it uses. The error shows up in one
of our files, not as a conflict.

## Known limitations

- **Live streams** are not supported: they have no `sidx`.
- **SABR:** SmartTube's main client (TV) gets more and more videos only in SABR, YouTube's own protocol, without
  direct URLs; then only the 360p file is left. `CastFormatFallback` then asks for the same video from the other
  clients SmartTube itself uses (Samsung TV, Android VR, old TV, iOS, Safari, mobile web) and keeps the first one that
  has direct URLs, downloading with that client's User-Agent. If none has them, it warns and casts the 360p file.
- **Nothing above 1080p.** The YouTube clients that give direct URLs (needed for casting) stop at 1080p; tested on a
  Chromecast with Google TV on a 4K TV: it never went above 1080p60. Only H.264 worked (AV1 and VP9 did not); so the
  list only offers H.264 up to 1080p60. The VP9/WebM DASH path is still in the code, but it is not in the list.
- **No Cast notification** for now: with the targetSdk 34 of SmartTube's variants, the Cast 21.3 library notification
  would fail on Android 14. 21.4+ fixes it, but needs a newer `androidx.core` than the one SmartTube enforces (1.9).
- Needs Android 5+ on the phone. Without **Google Play** (Fire TV) there are no Chromecasts; DLNA TVs still work.
- **DLNA**: speed is always 1×; DLNA TVs differ a lot, and only Samsung's behaviour was known when this was written.
  Each video takes a little longer to start than on a Chromecast, because its full index is built first.
- SmartTube now uses `androidx.media` 1.6.0 (required by the Cast library) instead of 1.2.0: confirm that the normal
  player still works fine.

## Languages

The cast texts (36 strings, `castbridge/src/main/res/values-*/strings.xml`) are in the same languages as the official
SmartTube: English (base), European and Brazilian Portuguese and 46 more. Apart from Portuguese, the translations were
made by AI and have not been reviewed by native speakers; a correction is just an edit to that language's file. The
diagnostic report (what YouTube gave each client) is technical and stays in English.

## Testing

- [x] Builds (GitHub Actions)
- [x] Login and recommendations work in the built app
- [x] The button appears in the player, opens the device list and connects to the Chromecast v2
- [x] Phone: button in the top-right corner; buttons fit in landscape and in portrait
- [x] During the cast the phone's video is covered by the thumbnail (no changing images)
- [x] The video starts on the TV from the point where it was on the phone
- [x] Pause, resume, seek forward and back
- [x] A big jump, close to the end of the video (26-minute video: ~2-3 s to resume, then the next video in
  the queue starts on its own)
- [x] Volume with the phone's keys
- [x] Next video (end of the video and manual choice) goes to the TV
- [x] Stop casting: the phone resumes from the point the TV had reached
- [x] The same on an Android TV / Google TV
- [x] DASH mode on by default: no stuttering on the Chromecast
- [x] 4K Android TV (Chromecast with Google TV, DIGI R2A): only H.264 works, up to 1080p60; YouTube gives nothing
  above 1080p
- [x] Quality question on the first connection to a new device; each device remembers its own
- [x] DLNA (Samsung): the TV appears in the list (or with Add TV by IP), asks for the OK and plays
- [x] DLNA (Samsung Q7F): YouTube's own 360p file plays, the fragmented HD file does not start
- [x] DLNA (Samsung Q7F): the HD file with the full index plays (build 57)
- [x] DLNA (Samsung Q7F): sound and image stay together; pause and resume
- [x] DLNA (Samsung Q7F): seeking is instant; subtitles can be switched; volume moves by 1 per key press
- [x] DLNA (Samsung Q7F): a 1 h 41 min video takes 17 s to start (its index is read first)
- [x] DLNA (Samsung Q7F): stop while the video is still loading
- [x] DLNA (Samsung Q7F): switching videos several times, and the next video at the end (build 58)
- [x] DLNA (Samsung Q7F): switching videos, and going to the next one at the end, with the old one paused (build 59)
- [x] DLNA (Samsung Q7F): a TV that stops answering stays in the list, as not answering (build 61)
- [x] Another app's "external downloader" button opens the video here
- [x] The list of TVs opens by itself for a video sent by another app (build 61)
- [ ] It does not for videos opened here, or with the switch off; while casting, a sent video goes straight to the TV
- [x] Android TV with Chromecast after the DLNA changes: works (build 61)
- [ ] Chromecast v2: the progress bar sometimes stays in front of the video (seen on build 61, cause not found; not the
  subtitles: it also went away with all 157 declared)
- [x] Chromecast v2: starts sooner with only the video's own subtitles declared (build 64; the same video took 8 s with
  none and 18 s with 157)
- [ ] Chromecast v2: choosing one of YouTube's translations opens the video again at the same point
- [x] Chromecast v2: the time to switch videos depends on the Wi-Fi (from the load to the image, four videos each: 6.4 s on
  average in build 65; 12.2 s and then 5.9 s in build 66). The same video took 15.4 s and 5.9 s with the same build: the
  phone had the data ready both times, sending it to the Chromecast was what took long
- [ ] Chromecast v2: a video stopped just after starting (once, build 66, on a slow Wi-Fi; the download of build 65 is back)
- [x] "360p H.264" on a Chromecast, and remembered for each device (build 70)
- [x] Chromecast v2, DIGI R2A and Samsung Q7F all play with build 70
- [x] Chromecast after the DLNA changes: Stop while connecting (build 70)
- [ ] Chromecast: "stopped on the TV" when ended with the TV's remote

## License

The code in this repository (`castbridge/`, `overlay/`, `patches/`, `scripts/`) is under the MIT license
([LICENSE](LICENSE)). The APKs include SmartTube, © 2020-present yuliskov, also MIT
([LICENSE-SmartTube](LICENSE-SmartTube)), and the Google Cast / Play services libraries, under Google's terms.
