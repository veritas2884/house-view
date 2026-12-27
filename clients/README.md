# House View native clients

This kit ships source only. Build and sign your own apps and verify access, audio and screen behavior on the target hardware before installation.

The Mac, phone, tablet and TV clients share a filtered display protocol. They contain an offline Birch Cottage demo, with no household credentials, names, photos or live addresses. **Explore a sample home** opens it before pairing. **Lock** returns to setup. Leaving the screen clears unfinished invitations and PINs when Android stops the activity, when an iPhone, iPad or TV app moves to the background, or when the Mac app becomes inactive. Only distribute generic code or builds that you sign. Do not share a paired profile, private invitation, settings, state database, card export or personal media.

To connect a real home, follow the [gateway guide](../gateway/README.md). Unlock with a device PIN. Use **Floors** to select a cutaway, then tap a thermostat marker. The vehicle view includes the last reported cable and power data. The health tile shows server readings and their sample time. On screens approved for native controls, choose **Devices** to search by name or room, or open a thermostat or vehicle tile directly. In **All controls** or **Devices**, review the setting and tap **Confirm** to submit it. On the authorized Android wall display, the shortcuts below use a shorter flow. After a delay, use Refresh to check the device report. A successful request alone cannot establish its physical result. Standard screens keep the signed-in HA handoff.

While the app is locked, a paired display shows the device’s local date and time, plus public weather when available. The heading shifts a few points each minute unless motion is reduced. The controls stay in place. The clock works without a connection and uses the device’s time format. The app leaves system sleep and screen saver settings alone.

On Android, tap **Voice** to listen or **Type** in its pop-up to use the keyboard. On Apple devices, **Talk** starts a voice turn after microphone permission. Use **Stop and send** or pause after speaking. **Ask** opens the text field and the optional follow-up conversation. End it with the on-screen action or say goodbye. The loop checks for a two-minute window or eight turns before starting another turn. The app releases the microphone between turns. On Apple TV, use remote dictation in the text field and select **Send and read aloud**. Dictation uses the device's system settings. Check audio routing, permissions, on-device support and remote focus on each actual device before unattended use. No wake word, background listening, phone dialer, push service or silent remote actuation is included.

## Shared Android wall view

An owner may opt one paired household display into wall mode using the gateway guide. It opens directly to the dashboard, including after sleep. The device registration and source address must match. Anyone at this screen can see its information and use its authorized controls. The app clears private content in the background and returns to the overview after three idle minutes. Background speech and the system calendar launcher are unchanged.

The exterior follows live conditions. Rain and snow use the mapped surfaces automatically. The active thermostat ring uses the current reading. The vehicle picture comes from the configured private vehicle artwork. Missing readings stay unavailable.

On the large portrait dashboard, use a landscape exterior with lawn along its bottom edge. The app extends the bottom 17% of the image in memory behind the controls and calendar. A wave of light, shadow or wind passes down the screen about once a minute. Rain splashes on the edges of the controls and snow collects there when the corresponding conditions are reported. Dry breezes are illustrative. The effects leave taps available, pause behind full-screen cameras and respect Android’s disabled animations setting. Tap the exterior for the 3D view.

### Return from other Android apps

On a dedicated, paired wall display, open **Devices → Settings**. In Android Accessibility, choose **Return to House View** and enable **Use Return to House View**. The shortcut is optional. Disable the same switch to stop automatic return. The normal Home button and launcher still work.

The optional service asks Android to reopen House View after five minutes without a reported interaction while another app or the launcher is in front. It uses the timing of selected accessibility signals only. It does not query the screen, inspect event contents, track app names or store an interaction history. The timer runs on the tablet. A locked or sleeping device stays that way. Active call modes defer return. Passive reading and video can time out. Some apps report few gestures or generate events automatically. Verify on the actual tablet after changing Android settings. Force-stopping the app or disabling the service can prevent return.

For a test, press Home and leave the screen awake and untouched for five minutes. Check that the normal wall dashboard reconnects. Then open another app, interact with it before expiry and confirm a fresh five-minute interval. Automatic return does not change the existing three-minute timeout for detail pages inside House View.

### Quick controls

Tap a thermostat or vehicle tile on a wall display with controls enabled. The card opens over the current page. **All controls** opens the detailed view. The full Devices screen is unchanged.

- Tap **−** or **+** to change the target. Repeated taps within 480 ms of each other produce one request for the final value. Returning to the original target within that window cancels it. The large dial shows room temperature. The number between the buttons is the target.
- Tap **Climate on** or **Climate off** for normal cabin mode. With a special or unknown preset, check **All controls**.
- Hold **Open frunk**, **Open trunk** or **Close trunk** for one second. A progress bar fills under the label. Release early or slide outside the button to cancel. A short tap sends nothing. The front lid has no close shortcut.
- The app checks the current setting and uses the gateway’s single-use review in the background. Unavailable or ambiguous functions stay disabled. When the result is uncertain, check the device before trying again. The app only retries reading the result.

On portrait wall displays, rotate a thermostat ring clockwise to increase the target or counterclockwise to decrease it. The dial previews the target. Lift to apply it once. A tap opens the quick card, including mode choices when supported. For separate heat and cool setpoints, use that card to pick which limit to change.

**Voice** opens over the Android dashboard and listens once. Pause or tap **Stop and send** to hear the reply. **Type** discards any unfinished recording and opens the keyboard on the same card. Typed answers stay silent. **Talk** switches back to voice. If microphone access is denied, the keyboard opens automatically. Use **Ask again** for one more turn, **Start conversation** after a spoken reply for hands-free follow-ups, or **Done** to close. The optional web setting makes public queries available to both text and voice. Results include their source. Treat questions as potentially public when web access is enabled.

**Spotify** opens the configured stereo group's current Music Assistant queue. Use the playback controls, shuffle, repeat or the volume slider. The slider sends one request on release. The group destination is fixed by the gateway. The app never starts playback when the card opens.

When enabled by the owner, open **Spotify → Find music**. Choose **Songs** or **Playlists**. Type a title and tap **Search**, or tap **Speak request** and say a title. A pause or **Stop and search** submits the phrase. Try “Play Here Comes the Sun by The Beatles” or “Play my jazz playlist.” Saying “play” here only searches. Tapping **Play now** starts the selected result on the displayed group. **Add to queue** adds the item using Music Assistant’s queue settings. **Now playing** returns to the controls.

Up to six results appear with their source, with exact matches first. Choices expire after two minutes or a new search. Camera alerts close the search. Quiet hours block both result actions. If the speaker result is uncertain, check the queue before trying again. The tablet uses the local speech pipeline for transcription. Submitted search terms may reach the configured streaming provider.

### Cameras

When configured, camera previews refresh about every two seconds above the calendar. Tap one for a full-screen muted live view. Drag across the last day, step by one minute or choose an event to start three seconds before it. Successful recordings continue in eight-second segments until live. A recorded frame can appear if the clip cannot play. Tap **Live** to go back or **Close camera** to dismiss.

A new vehicle detection or doorbell ring opens the matching camera for 30 seconds while the wall app is in the foreground. A ring takes priority over vehicle activity. Repeated detections on the same camera are suppressed for 12 seconds. **Keep open** and history controls cancel the timeout. Leaving the app clears the video. Alerts stop an active microphone or voice reply. Camera audio remains muted.

### Four weeks

On larger portrait wall displays all 28 dates fit below the exterior and the device row. A +N count means more events are available for that day. Tap the date to read every title and time. **Highlights** opens the additional readings.

Tap **Connect Google Calendar** and allow Android calendar reading on the wall display. Choose up to six locally synced Google calendars and tap **Show**. Only select calendars that are appropriate for this shared screen. Tap a date for titles and times or use the arrows to page by 28 days. The first page begins today. To remove all events, open **Calendars**, clear the choices and confirm. Revoke permission in Android settings to disable access.

This reader uses Android Calendar Provider. Android permission covers all device calendars. The app requests event rows for the chosen IDs only. It displays private, confidential, unknown-visibility and free/busy-only titles as Busy. Ordinary titles follow the access flag supplied by the sync provider. It excludes declined and cancelled occurrences. All-day dates use UTC, while timed events use the device’s local time. The view listens for provider updates and rereads local data every 15 minutes while open. Google sync is independent. No event titles, Google credentials, feeds or calendar IDs are sent to the gateway. Local preferences store only fingerprints of the selected sources. Clearing an app selection has no effect on the original calendar.

Tap **+ Event** in the header or open a date and add an event. Android may request calendar write access. That system permission covers all local calendars. House View permits insertion only on selected, syncing calendars with contributor access or higher. Choose a destination, title, date and either a same-day interval or an all-day event. You can mark it private. Only **Save** inserts a record. The app verifies the local insert, and Google Calendar handles syncing. If verification is uncertain, check the calendar before retrying. There is no edit, delete or invitation action in the wall app.

## Apple

Use XcodeGen from the apple folder and open the generated project. Targets are HouseMac, HouseMobile for iOS and iPadOS, and HouseTV for tvOS. Minimum versions are macOS 14, iOS 17 and tvOS 17. Set your own bundle identifiers and signing team before private device distribution. The following builds check compilation without provisioning or publishing.

```sh
cd apple
xcodegen generate
xcodebuild -project HouseView.xcodeproj -target HouseMac -sdk macosx -configuration Release CODE_SIGNING_ALLOWED=NO build
xcodebuild -project HouseView.xcodeproj -target HouseMobile -sdk iphoneos -configuration Release CODE_SIGNING_ALLOWED=NO build
xcodebuild -project HouseView.xcodeproj -target HouseTV -sdk appletvos -configuration Release CODE_SIGNING_ALLOWED=NO build
```

### Optional Mac enrollment check

A trusted local setup helper can launch the built Mac executable and pipe in a single-use invitation and screen PIN on two lines. The app accepts a pipe only. Never type credentials into command arguments, logs or shell history. Use a private hidden prompt in the helper.

- `--check-invitation` consumes a temporary invitation, verifies the locked profile, unlocks, reads the live stream and relocks. The helper must revoke the temporary device afterwards, even on failure.
- `--pair-invitation` performs the same checks and stores the device identity in the Mac Keychain. Existing pairing data is never replaced. Open the app normally and unlock with your PIN. Keep the device ID in your private owner records. If setup fails, revoke the failed invitation from the owner computer before retrying.

The normal invitation file and sample home continue to work independently.

## Android

Use JDK 21, Gradle 8.13, Android SDK 36 and build tools 36.0.0. Minimum platform is API 26. The pilot variant uses a separate application ID, disables debugging and signs with the local development key. Use a dedicated release key and a supported installation path before handing builds to other homes. Never include a keystore in the setup kit.

```sh
gradle -p android :app:assemblePilot
```

## Offline interoperability

Run from the clients directory with the gateway virtual environment available, Xcode on the Mac, and Android tooling on PATH. The fixture runs on loopback and port 18473 must be free on loopback. The Android harness removes its temporary invitation on exit. Check the test reports for failures and skipped tests. A standalone Gradle run skips the loopback case without the fixture. The interoperability tests exercise the production client code for certificate rejection, enrollment, lock, filtered snapshots and live updates. Ten API 34 display tests cover portrait and landscape layout, privacy after backgrounding, the locked clock, the wall view, calendar redaction and date math, and the thermostat review flow and a simulated lid gesture. Six quick control tests check batching, readback, cancellation, stale reports, timeouts and repeated touches. The first run downloads test dependencies. These tests do not verify a physical screen, microphone, audio routing or device credential store.

```sh
xcrun swiftc -sdk "$(xcrun --sdk macosx --show-sdk-path)" apple/Sources/Connection.swift tests/Smoke.swift -o /tmp/house-view-smoke
../gateway/.venv/bin/python -B tests/second_home.py /tmp/house-view-smoke
../gateway/.venv/bin/python -B tests/second_home.py "$PWD/tests/android-loopback.sh"
```

### Wall 2.0

Voice opens response cards for weather, climate, vehicles, music, server load, available camera history and supported current questions. Tap an event to start the existing muted history player. Music requests need a choice before playback. Spotify shows current artwork when available and a decorative playback animation. Swipe the record left or right to skip. The Library saves favorites and the last 16 tracks observed on this wall. Reopening one searches for the title. Up next shows 24 entries per page, marks Autoplay, and allows dragging eligible future requests within the current page. Show house returns to the weather view while music is playing.

### 2.5 · Planning and the shared wall

Select a date to see its timeline. The exclamation mark flags overlapping timed events. Pick a start and a travel buffer to see when to leave. Compare the latest available battery reading with your desired charge. Daily forecasts appear only where the local weather service has data. The app uses no destination, traffic or range data. Calendar processing stays on the device and private titles stay masked.

**Family** opens room notes, Leaving Check and Highlights. Write or dictate a draft, then tap **Post**. Local speech transcription uses the existing gateway. Up to five notes, tasks or shopping lists appear for 48 hours. Anyone at the wall can show hidden notes. Avoid sensitive information.

Leaving Check uses only the configured front door. Hold through the verification and progress bar to request a lock. Releasing early cancels. A new status report must confirm the result. If verification fails, check the door in person. Vehicle actions remain in the vehicle card.

### 3.0 · Interactive house

Tap the exterior photo. Select a level, drag to orbit or tilt, and pinch to zoom. **Reset view** restores the camera. The thermostat tint compares the measured temperature with a single setpoint. Daylight uses the configured front bearing and available solar position. An EV symbol marks a recent home report. Its position is illustrative. **Cameras** shows recent sensor activity and opens the corresponding live view. **Rooms** opens a note draft. **Today**, **Leaving Check**, **Spotify** and **Voice** open the respective tools.

The illustrated **Floor plans** remain available when the model or renderer cannot load. The 3D view requires a private model, independent wall permission and compatible on-device graphics. The shared app contains no real building geometry.

### 3.3 · Living exterior

In portrait wall mode the exterior responds to solar elevation, weather and season. The window glow, holiday lights and seasonal details are artwork. The parked vehicle requires a recent home report and a configured cutout. Its position is illustrative. Between 10 PM and 6 AM, an idle dashboard switches to a clock after three minutes. Tap to return. A camera alert interrupts the clock.

### 3.4 · Front door

An awake, unlocked wall with Return to House View enabled checks for a new front-door ring when another app is visible. The gateway permits the registered wall with camera access to check a 12-second ring signal. It never returns media on that route. Camera playback requires the foreground session. The normal five-minute timer remains in effect. Disable Return to House View to stop both task switches. The service never reads the other app's content.

An unattended ring interruption returns to the previous task after the camera times out. **Keep open** or **Mini view** stays in House View. Drag the miniature video within the dashboard. **Open Protect** hands off to the installed camera app where audio controls depend on the signed-in account. The camera tile lists recent rings and package detections from recorded history, including test rings. Mark reviewed clears the badge through that time. Detection does not establish that a package is still outside.

### 3.5 · Briefing

Tap the line above the calendar grid for the day plan, forecast, family note count and available vehicle reading. Evening summaries include tomorrow. This is a local, silent summary of selected calendars. In a date's **Day planner**, choose an appointment, adjust the travel buffer and pin the departure. The wall stores one event ID, start and buffer. It highlights the departure within 20 minutes and provides a Leaving Check shortcut. No routing or traffic data is used. Changing the appointment's start invalidates that reminder.

### 3.6 · Planner and routines

**Family → Planner** is shared on the wall only. A date in the calendar also links to it. Add groceries, recurring chores, dated notes, reminders, countdowns and dinners for the selected week. Groceries remain until checked off. Recurring items can be completed on their due day. These items are separate from the short-lived room notes and do not create Google Calendar events. Anyone at the wall can see and edit entries. Remove old items to free space at 250 entries.

**Family → Routines** offers Good Morning, Leaving Home, Movie Night, Good Night and Vacation. Select a routine, choose **Customize**, then save any desired single-setpoint zones and optional stereo pause or resume. There are no default writes. Review the listed actions before running them. The app requests each change once, checks thermostat readbacks and stops at the first unconfirmed step. Check actual settings before retrying. The lock still requires its separate hold. No security, garage, lighting or alarm commands are included in presets.

### 4.0 · Reliability

The wall reconnects if the live feed stops updating for 45 seconds. While offline, only the clock and last public weather reading (up to two hours, labeled with age) are available. Device commands are never queued for later. Stale camera previews clear after nine seconds without a new frame. Thermostat and vehicle tiles label the last update after an hour. A device can report the same value for a long time.

**Devices** shows the wall's recent frame time, motion setting and Android thermal status. Repeated slow rendering or thermal pressure pauses decorative animation. The idle night clock dims only the app window. If Android rebinds the enabled return service following a recent crash, the first idle wait can shorten to 20 seconds, limited to one recovery in 30 minutes. Normal app switching retains the five-minute timer. A locked or sleeping tablet stays locked or asleep.

### 4.1.3 · Driveway lighting

The portrait exterior places the car, cable and charging post on the same ground as the house. The right-side light follows the direction in the exterior artwork. Clouds, precipitation and daylight change the fill and shadows. The roof and window overlays move with the photo. Vehicle status remains separate so a longer charging label never shifts the tires. The contact positions assume the supplied three-quarter vehicle angle and landscape house proportions.

### 4.1.1 · Driveway and media server

On the portrait wall, tap the car or its battery label to open the existing vehicle controls. A steady cable means plugged in. A mint bolt means charging. The light travels down the cable when scene animation is active. The small vehicle label remains available during music playback, when the vehicle is away or when its location or art is unavailable. The house itself still opens the floor view.

An opted-in media server tile opens eight native, read-only sections. Choose **System** for 10-minute and 24-hour trends, **Containers** to sort by usage, and **History** for recent playback and top viewers. Anyone at the wall can see viewer IDs, playback titles and posters while this panel is open. Leaving the panel drops the in-memory poster cache. If the relay is down the wall shows its usual health summary and retries. A review strip groups active warnings, distinguishes intentionally sleeping and held containers, and lists failures first. The website and its authentication remain separate.
