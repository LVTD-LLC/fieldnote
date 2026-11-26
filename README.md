# Fieldnote

A private voice notebook. Record a thought, put the phone away, and return to a searchable library. The native Kotlin app lives in `apps/android`. The desktop MCP bridge lives in `tools/mcp`. Both use the Android app’s local database.

## Try it

1. Open **Fieldnote**, tap **Record a thought**, and allow microphone access. Notification permission lets Android show a stop control while the screen is locked.
2. Try “On Friday I need to book a hotel in Madrid for the conference.” Tap **Stop & save**. Open the thought to read the transcript and see its tags and date mentions. Tap a tag to browse related thoughts, or use **Browse tags** in the library.
3. Open **Recall** and ask “Where is the conference?” Tap a quoted answer or passage to open its source.
4. For home-screen capture, add **Fieldnote** from the launcher’s widget picker or choose **⋯ → Add recording widget** in Fieldnote. Tap **Record**, then **Stop & save** on the widget. Android asks for microphone permission on first use. The launcher shortcut **Record a thought** also opens the recording screen.

Recording continues while the screen is off. Processing starts when capture ends. If Android interrupts processing, reopening the app resumes pending notes. Choose **⋯ → Audio retention** to keep audio for playback or automatically delete it after the transcript and search index are saved. Auto-delete is the default for new recordings. Each recording uses the setting in effect when it starts. Failed and silent recordings keep their audio for retry. Recordings made before this setting was introduced keep their originals.

## Scheduled and continuous recording

Open **⋯ → Recording mode** and choose **Daily schedule** or **24/7 recording**. For a daily schedule, choose a start and stop time in the phone’s local time zone. A stop earlier than the start ends the following day. Tap **Apply**. Android may ask for microphone or alarms-and-reminders access. The default mode is **Manual**.

The daily schedule arms a foreground service while Fieldnote is visible. Its notification shows when the schedule is waiting. The microphone opens at the start and closes at the stop, including with the screen off. The schedule repeats daily and recalculates on clock or time-zone changes. **24/7 recording** opens the microphone immediately. To turn off automation, choose **Manual** or tap **Turn off** in the notification.

Both automatic modes keep one microphone stream open and rotate its output every 960,000 samples (60 seconds). A separate worker transcribes and indexes each closed block while capture continues into the next one. The final partial block is processed too. Successfully processed audio is deleted, including silent blocks, regardless of manual audio retention. Failed blocks keep their audio for retry. If inference falls behind, unprocessed blocks queue on the phone.

After a reboot, force-stop or revoked permission, open Fieldnote and reapply the saved mode to resume. Android controls service restarts, and calls or microphone privacy settings can interrupt audio input.

## What runs on the phone

| Function | Implementation |
| --- | --- |
| Audio | Mono 16 kHz PCM WAV in app-private storage |
| Multilingual transcription | Quantized Whisper base, decoded by whisper.cpp on the CPU |
| Organization | An opening-line title, MiniLM topic classification and transcript-derived keywords or phrases, plus English date mentions preserved as spoken |
| Retrieval | Local 384-dimensional MiniLM passage embeddings, cosine similarity, phrase and tag boosts, and exact tag lookup with `#tag` |
| Answers | MobileBERT reads the top passages and selects a quoted answer when it scores above the model’s unanswered option |
| Storage | SQLite for notes, tags and vectors, with optional private audio |

All weights ship in the APK. The Android manifest requests no internet permission. Fieldnote detects the spoken language and transcribes in that language. For short notes, select a language under **Spoken language** in the menu. Tags, date detection, semantic search and question answering are optimized for English. “Tomorrow” is kept alongside the recording timestamp. Recall can retrieve several recordings and extract a specific answer from one of them. Multi-note synthesis and calendar scheduling are future work.

Model sources include [Whisper base](https://huggingface.co/ggerganov/whisper.cpp), [MiniLM](https://huggingface.co/Xenova/all-MiniLM-L6-v2), and [MobileBERT SQuAD v2](https://huggingface.co/onnx-community/mobilebert-uncased-squad-v2-ONNX). The fetch script pins model revisions and SHA-256 digests.

## Build and install

Use JDK 17, Android SDK 36, NDK 27.1.12297006 and CMake 3.22.1. Set `ANDROID_HOME` to the SDK directory or set `sdk.dir` in `apps/android/local.properties`.

```sh
git submodule update --init
./tools/fetch-models.sh
cd apps/android
./gradlew installDebug
```

The default package supports ARM64 devices on Android 11 or newer. For an x86-64 emulator use `./gradlew -PtargetAbi=x86_64 installDebug`. Use `ANDROID_SERIAL` to select a device when several are connected.

## Device check

The instrumentation runner checks daily, overnight and daylight-saving boundaries, verifies sample-exact rollover, transcribes a minute of fixture audio while the following block is open, decodes an 11-second public speech clip, indexes temporary notes, checks their tags and dates, retrieves a paraphrase, and verifies a source-grounded answer. It uses a separate database and removes its fixtures on completion.

```sh
cd apps/android
./gradlew installDebug installDebugAndroidTest
"$ANDROID_HOME/platform-tools/adb" shell am instrument -w dev.fieldnote.test/dev.fieldnote.DeviceCheck
```

## Connect an MCP client

Connect the phone to an ADB-authorized computer. In Fieldnote, open the top-right menu and enable **Agent access**. Configure a local stdio MCP server in the client with the following settings, adjusting the script path for your checkout.

```json
{
  "mcpServers": {
    "fieldnote": {
      "command": "uv",
      "args": ["run", "--script", "/absolute/path/to/fieldnote/tools/mcp/fieldnote.py"]
    }
  }
}
```

The bridge offers one read-only tool, `search_thoughts(query)`. It returns matching transcript excerpts, note IDs, timestamps, tags and date mentions. Search runs on the phone and the requesting agent receives those excerpts. Turn off **Agent access** to revoke access. The bridge finds ADB through `PATH`, `ANDROID_HOME`, `ANDROID_SDK_ROOT` or the default Linux SDK path. Set `ADB` to override the executable.

## License

Fieldnote's original code uses the [MIT License](LICENSE). Third-party components, fonts and model weights retain their respective licenses. See the [third-party notices](apps/android/app/src/main/assets/licenses).
