# Scorer

A music notation app for Android phones and tablets, in the spirit of
MuseScore, Sibelius and Flat: write and edit scores on the device, play them
back, and keep them in sync with Google Drive. Scores are stored as standard
**MusicXML**, so they open in any desktop notation program.

Built with Google Play distribution in mind; CI also produces APKs you can
sideload.

> Working title: "Scorer" and the application ID `uk.co.mfrost.scorer` are
> placeholders. Change them before the first Play Store upload, because a
> published application ID can never change.

## Features

- **MusicXML in and out.** Import `.musicxml`, `.xml` and compressed `.mxl`
  files from the system file picker, or use "Open with" from a file manager,
  Drive or email. Export or share a score as MusicXML, an A4 **PDF**, or MIDI.
- **Engraved notation** using the [Bravura](https://github.com/steinbergmedia/bravura)
  SMuFL font. Supports clefs, key and time signatures, chords, multiple
  voices, multi-staff instruments (piano), ties, dots, triplets, automatic
  beaming, accidentals, ledger lines, tempo marks, and double and final
  barlines. Key changes print naturals cancelling the old key, and ties
  continue across system breaks.
- **Imported scores look as written.** Lyrics (hyphenated across syllables,
  with melisma lines), dynamics, text directions such as "Langsam, innig.",
  hand-made beaming and fixed stem directions are kept and drawn. Editing
  the rhythm of a hand-beamed measure switches it back to automatic beaming.
  No title or tempo mark is added that the file doesn't have.
- **Responsive layout.** Music wraps into systems that fit the screen and
  re-flows when you **pinch to zoom** (0.5×–4×), keeping your place. Lines are justified, and staves are spaced by
  their actual contents.
- **Note input** works like desktop notation programs. Pick a duration (and
  dot, triplet or accidental) and tap the staff. The note goes in at the
  tapped beat and pitch, overwriting what was there, so measures stay full.
  **+ Chord note** adds pitches to the chord at the tapped beat. Tap above
  or below it. **Voice 1 / Voice 2** write two independent lines on one
  staff, such as a melody and an inner part, with stems up and down.
- **Editing.** Select a note to change its duration, accidental or pitch
  (by step or semitone), tie it, or delete it. Insert, append or delete
  measures. Change key, time signature, clef and tempo from any measure.
  Unlimited undo and redo.
- **New scores** from 22 instrument presets. Transposing instruments
  (B♭ clarinet, F horn, …) get the right written key and sound at concert
  pitch.
- **Local MIDI playback** through Android's built-in synthesiser. It works
  fully offline, and a cursor follows the music.
- **Google Drive sync.** Two-way sync to a folder (default `Scorer`), with
  each score as an ordinary `.musicxml` file. It runs every few minutes
  while the app is open, periodically in the background via WorkManager,
  and on demand. Conflicts resolve last-write-wins.
- **Offline first.** The local library is the source of truth. Autosave is
  debounced, and writes are atomic.
- **Light, dark or system theme**, chosen from the library's menu (Theme),
  with Material You dynamic colour on Android 12+.

## Tech overview

Two Gradle modules:

- **`:core`** is plain Kotlin/JVM with no Android dependency, unit-tested with
  JUnit. It holds everything about music:
  ```
  core/src/main/kotlin/uk/co/mfrost/scorer/core/
  ├── model/       # immutable Score/Part/Measure/Voice/Event, Fraction time,
  │                #   accidental rules, beam & tuplet grouping
  ├── musicxml/    # MusicXmlReader (partwise, .mxl) / MusicXmlWriter (4.0)
  ├── midi/        # MidiWriter (SMF type 1) + PlaybackTimeline for the cursor
  ├── layout/      # LayoutEngine: score -> positioned glyphs/lines, hit testing
  ├── edit/        # Edits (pure note-entry/editing ops), History (undo), Templates
  ├── library/     # ScoreStore: one .musicxml file per score + index
  └── sync/        # SyncPlanner: the two-way sync rules
  ```
- **`:app`** is the Android shell: Jetpack Compose UI, a `Canvas` renderer for
  the layout's primitives (`render/ScoreRenderer.kt`), `MediaPlayer` MIDI
  playback, and Google Drive sync over REST.
  ```
  app/src/main/java/uk/co/mfrost/scorer/
  ├── MainActivity.kt       # Compose host, Drive sign-in, file intents
  ├── ScorerApp.kt          # Application; owns the ScoreStore
  ├── render/               # draws layout primitives with Bravura
  ├── playback/MidiPlayer.kt
  ├── sync/                 # DriveSync, background SyncWorker, coordination
  └── ui/                   # library, editor, palette, dialogs, view model
  ```

Layout works in **staff spaces**. The renderer multiplies by the
on-screen staff-space size, and the music font is drawn at four staff spaces
per em, per SMuFL. All rhythmic values are exact fractions of a whole note,
so measure-fullness checks and tuplets never suffer from rounding.

The model holds only what the app can show and edit. Anything else in an
imported file is dropped at import, including lyrics, dynamics,
articulations, slurs, grace notes and repeats. See **Limitations**.

## Building

You need JDK 17 and the Android SDK (`compileSdk` 37.1). The Gradle wrapper
is checked in.

```bash
./gradlew :core:test        # fast JVM tests for the engine
./gradlew assembleDebug     # app/build/outputs/apk/debug/app-debug.apk
./gradlew installDebug      # install on a connected device
```

See [`CLAUDE.md`](CLAUDE.md) for the style guide (Kotlin/Android conventions
and commit message format). It applies to human and AI contributions alike.

## Continuous integration

`.github/workflows/build.yml` runs on every push and pull request (and via
manual dispatch). It:

1. sets up JDK 17 and the Android SDK,
2. runs the unit tests (`./gradlew test`) and uploads reports if they fail,
3. builds the debug APK (`assembleDebug`) and runs Android Lint (`lintDebug`),
4. uploads the APK (`scorer-debug-apk`) and the lint report,
5. when the release keystore secrets are configured, also builds a signed
   release APK and AAB (`scorer-release-apk`, `scorer-release-aab`),
6. on `main`, uploads the AAB to the Play Console **internal** track when
   `PLAY_SERVICE_ACCOUNT_JSON` is set, then tags the next `vX.Y.Z` and creates
   a GitHub release.

Version names come from Git tags. Version codes are the UTC Unix timestamp,
so every CI build can update an installed one. Play caps codes at
2,100,000,000, so this scheme must be replaced before 2036.

### Release signing secrets

Generate a keystore (keep it safe, never commit it):

```bash
keytool -genkeypair -v -keystore scorer-release.jks -alias scorer -keyalg RSA -keysize 2048 -validity 10000
base64 -w0 scorer-release.jks   # value for KEYSTORE_BASE64
```

Add the repository secrets `KEYSTORE_BASE64`, `KEYSTORE_PASSWORD`,
`KEY_ALIAS` and `KEY_PASSWORD` under **Settings → Secrets and variables →
Actions**. For Play uploads, also add `PLAY_SERVICE_ACCOUNT_JSON`: a Google
Cloud service account with release permissions in the Play Console. Upload
the first AAB to Play by hand, because the API can't create the app listing.

### Claude-assisted issue triage

These are the same two workflows as in Inkfold. When an issue is opened,
`claude-issue-plan.yml` posts a static comment. Nothing is sent to Claude
until the repository owner comments exactly `/approve`. Then
`claude-issue-implement.yml` implements the issue on a branch and opens a
PR, which still needs review and merge. That step needs an
`ANTHROPIC_API_KEY` repository secret.

## Enabling Google Drive sync

Sync is optional; the app works fully without signing in. Google ties OAuth
clients to the app's signing certificate, so you need your own:

1. In the [Google Cloud Console](https://console.cloud.google.com/), create a
   project and **enable the Google Drive API**.
2. Configure the **OAuth consent screen**. External is fine. Add the
   `.../auth/drive.file` scope, and add your account as a test user while the
   app is unverified.
3. Create an **OAuth client ID → Android** with package name
   `uk.co.mfrost.scorer` and the SHA-1 of the keystore your installed APK is
   signed with:
   ```bash
   keytool -list -v -keystore ~/.android/debug.keystore -alias androiddebugkey -storepass android -keypass android
   ```
   CI debug builds use a throwaway keystore. To sync from a CI build,
   install the signed release APK and register that keystore's SHA-1. Once
   the app is on Play, also register the **Play App Signing** certificate's
   SHA-1 (Play Console → Setup → App integrity).
4. In the app, open the overflow menu → **Sign in to Google Drive**.

The app uses the `drive.file` scope, so it only sees files it created. A
`.musicxml` file that you drop into the Drive folder from a computer won't
sync. Import it instead: the system file picker can open files from Drive.
**Sync log** in the overflow menu shows what recent passes did. "Error 10"
at sign-in means the installed APK's certificate isn't registered (step 3).

## Limitations / roadmap

- Not yet modelled, so dropped on import: lyrics, dynamics and hairpins,
  articulations, slurs, grace notes, repeats and endings, chord symbols,
  ornaments, mid-measure clef changes, and multi-movement layout. Playback
  ignores repeats.
- Note input is tap-on-staff. Planned: an on-screen piano keyboard, MIDI
  keyboard input, copy and paste, range selection, and pinch-to-zoom.
- Playback uses Android's built-in General MIDI synth, so sound quality
  varies by device. A bundled SoundFont synth is a possible upgrade.
- Slurs aren't modelled yet. A tie between two different pitches is drawn
  from one note to the other, but it's still saved and played as a tie,
  not a slur.
- Tuplets other than triplets can't be entered (they import and play fine).
- Bundled font: Bravura © Steinberg Media Technologies GmbH, SIL Open Font
  License 1.1 (`app/src/main/assets/licenses/bravura-OFL.txt`).
