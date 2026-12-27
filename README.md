# House View for Home Assistant

Build an interactive dashboard around a photo of your home. See wind-driven rain or snow meet the roof, check room temperatures and track vehicle charging. The first card runs in Home Assistant using its current sign-in. It starts read-only.

[Download setup ZIP](https://github.com/veritas2884/house-view/releases/latest/download/House-View-Setup.zip) · [SHA-256 checksum](https://github.com/veritas2884/house-view/releases/latest/download/SHA256SUMS.txt) · [Release notes](https://github.com/veritas2884/house-view/releases/latest) · [AI setup guide](AI_SETUP.md)

## Start here

**Using an AI assistant?** Give it this prompt.

> Set up https://github.com/veritas2884/house-view on my own Home Assistant. Follow AI_SETUP.md. Start with a separate read-only dashboard, my weather and an exterior photo I choose. Keep my current dashboards intact and verify everything after a reload.

**Setting it up yourself?** Extract **House-View-Setup.zip**. Open **Try House View.html** for a fictional home, then **Set up House View.html** for the offline wizard. Both pages are in the release ZIP. If you cloned this repository, the dashboard card is ready to use directly from `house-view.js`. The instructions below cover a manual installation.

**Want a native wall display?** The [optional gateway](gateway/README.md) and [native client source](clients/README.md) are a separate install. Features such as live camera review, the four-week Android calendar and music controls require the relevant integrations and configuration. The release does not include signed apps.

## Set up a household

1. **Choose a private dashboard.** The homeowner signs in and uses an account allowed to edit dashboards and manage resources. Treat a custom card like any JavaScript running in a signed-in session. Review the file and use a trusted copy. Anyone who can see the dashboard can see its configured readings. Use device and HA sign-in controls on shared screens.
2. **Install the code.** Place only `house-view.js` in the HA configuration directory under `www/`. If you just created that directory, [Home Assistant may require a restart](https://www.home-assistant.io/integrations/http/#hosting-files). Choose a convenient maintenance window. Never put private photos or dashboard configuration in that folder. Files served under `/local/` are publicly accessible to anyone who can reach that server.
3. **Register the module.** In Settings → Dashboards, open the menu and choose Resources. Enable advanced mode in your profile if necessary. Add `/local/house-view.js?v=414` as a JavaScript module and reload the browser. [HA resource instructions](https://developers.home-assistant.io/docs/frontend/custom-ui/registering-resources/)
4. **Prepare your photo.** Use a straight-on image at 16:9 with the whole roof visible. Remove identifying details and location metadata. Upload a JPEG, PNG or WebP up to 12 MiB to the top level of **My media**, using a simple filename like `front.jpg`. The default [local media folder](https://www.home-assistant.io/integrations/media_source/) requires an authenticated session. Other authorized HA users may have access. Keep the photo out of the shareable ZIP.
5. **Add the card.** Edit a dashboard, add House View and enter the filename alone. The card uses the default local media source. A second file with identical framing can supply a daylight scene. When set, the card watches `sun.sun` and switches automatically. If search does not list it, add a Manual card with `type: custom:house-view`. Use the visual editor to choose your weather entity, up to two thermostats, a vehicle battery in percent, its charging status and two optional numeric server sensors. Assign display names that are appropriate on a shared screen. You can also choose a transparent vehicle image from My media. Leave any unused fields empty.
6. **Place lights.** Choose Light, select a light and tap its window. Repeat to move a marker. You can have up to 12. The numbered marker shows reported state. It does not switch anything.
7. **Trace the exposed surfaces.** Choose Roof, Ledge, Paving or Ground and tap four corners in order, starting at the far left, then far right, near right and near left. For a roof, start along the ridge and finish along the gutter. Use a separate outline for each visible convex piece. Leave windows and vertical walls clear. Trace up to 32 pieces. Remove any incorrect outline, then redo it. The editor displays the same crop as the card.
8. **Check direction.** Enter the bearing looking out of the front door, clockwise from north. An empty bearing assumes the door faces south. For an angled photograph use the bearing from the house toward the camera. Save and compare the reported temperature and light states with HA. Check small and large screens and reduced motion. To uninstall, remove the card, unregister the resource if unused and remove the files you installed.

## Climate and vehicle readings

A thermostat dial shows the reported room temperature. The separate target shows the setpoint or the low and high limits. The card shows Heating or Cooling only when the thermostat reports that action. Heat mode and Cool mode describe the selected mode, including when equipment is idle.

Select the battery percentage and charging status from the same vehicle. The status must be a sensor reporting charging, starting, stopped, complete, disconnected or no_power. Unknown statuses do not imply an unplugged vehicle. The update times refer to HA entity updates in the viewer's time zone. The vehicle may be asleep and its last readings may be older. The card does not request a vehicle refresh, send commands or read location. The optional vehicle illustration is independent of presence.

Weather details remain available in a compact row when any device tiles are present. On narrow displays the two thermostats sit above a full-width car tile. Test portrait and landscape modes after setup. When upgrading, change the resource version query and reload any open dashboards.

## Floor plans and controls

Place clean PNG, JPEG or WebP drawings in My media. Verify that everyone who has access to this HA media library may see them. Plans load one at a time when opened and use the same authenticated request as the exterior. The optional `floors` list supports up to six levels. Each has a `label` and a `photo`. Use `blueprint: true` to show dark ink on white paper as light lines. Optional `zoom` from 1 to 2 removes side margins. Specify `zone: first` or `zone: second` with `x` and `y` percentages of the original picture, measured from its top left. Use the marker for an approximate location. The marker and detail follow the same live climate reading as the main tile.

For a stacked house, set `cutaway` on every floor. Each cutaway uses two pre-rendered PNG images in My media, one shallow elevation for the stack and one steeper view for a single floor. For a thermostat, provide the marker position in the steeper image as percentages. The original `photo`, `x` and `y` still refer to the plan. The following example goes inside one floor entry.

```yaml
cutaway:
  stack: level-overview.png
  photo: level-cutaway.png
  x: 36
  y: 54
```

**Floors** opens the stack. Select any level, tap **Plan** for the drawing or **All levels** to return. The views have fixed angles and illustrative furniture. Never put these assets under the publicly served www directory.

**Controls are off by default.** Select **Open native HA device controls** in the editor or set `controls: true` to enable them for every signed-in viewer of this card. On a shared display, the account signed in there determines what a visitor can operate. Use a suitable HA account and lock the display when unattended. A hidden button is not a permission boundary.

Choose the vehicle to see its device menu. Choose a mapped thermostat to see its floor, then tap the marker or **Device controls**. Each menu opens HA's standard more-info panels for enabled entities registered to that device and available to the viewer. Expand collapsed sections for extra readings and controls. Commands, permissions, entitlements and any confirmations are handled by Home Assistant and the underlying integration. Opening a menu issues no commands. Operating a control in a native panel can have real effects, including unlocking or waking a vehicle. Dashboard readings remain passive. Disabled entities and integration-specific service calls without native entity panels are outside this menu.

## Optional conversation

Use a dedicated conversation agent with no tools or device control. Verify the server configuration and provider first. The card requires a conversation entity advertising zero supported features, checks the configured pipeline and its three engine IDs, and never falls back to a native command interpreter. A zero feature flag alone cannot establish the model's permissions. Only enable this after verifying the backend. Leave `assistant` out to disable the feature. Example values below are placeholders for IDs in your own Home Assistant.

```yaml
assistant:
  name: Guide
  pipeline: your_pipeline_id
  agent: conversation.example
  stt: stt.example
  tts: tts.example
```

- **Check** handles recognized questions about the outdoor report, room temperatures and vehicle charge from the current card. The browser displays its answer locally. **Send** sends the entered text to the configured agent. It can involve a cloud provider. The card does not attach device readings, location or artwork. Session transcripts may be retained by HA, the agent or its providers.
- On a [secure microphone-enabled origin](https://developer.mozilla.org/en-US/docs/Web/API/MediaDevices/getUserMedia), the main voice button requests microphone access and begins listening on tap. A pause of about 1.15 seconds after detected speech or tapping **Stop** ends capture. It transcribes the question through HA. A recognized local question gets an automatic spoken answer on this device. Other questions stay in an editable draft until you choose **Send**. Use **Close** to cancel. Silence cancels after eight seconds. Recording is capped at 20 seconds. Check your configured speech provider before recording. Enter only checks local questions. No wake word or background listening is enabled.
- **Text** opens the editable conversation. **Speak** in that panel records a draft. Use **Finish** and check it before sending. Browsers without direct microphone access can use voice clips up to 4 MiB and 20 seconds or keyboard dictation, which follows the device's privacy settings.
- **Listen** sends up to the first 1,200 reply characters to the configured synthesis engine and plays the result on the current device. The card never calls a household speaker service. **Stop** ends capture, playback or waiting. An already submitted question may still finish on the server. Closing the sheet, switching viewers, hiding the tab, losing HA connectivity or three minutes of inactivity clears the on-screen session. Reopening starts a fresh conversation. Nothing is saved to browser storage by the card.

See the [Assist pipeline protocol](https://developers.home-assistant.io/docs/voice/pipelines/) and the [conversation interface](https://developers.home-assistant.io/docs/intent_conversation_api/) for the speech-stage and conversation contracts.

## Highlights and detail views

Enable **Show highlights and live details** in the card editor. Select optional humidity sensors for the two zones and map the charger cable, charge limit, power, rate, finish time, charge switch, port and climate to entities for the same vehicle. The readout shows the last known state. Charging motion stops with a stale report. Open a control to inspect its signed-in Home Assistant panel. Opening a panel sends no service call. Only confirmed device matches get shortcuts.

The highlights rank up to three conditions, including a reported backup problem, low free storage, weather changes, a gap from a thermostat target, and an interrupted charge. Missing data never counts as zero. **Forecast** requests the next 12 hourly entries while its sheet is open. Optionally connect a local rain-rate sensor in mm/h or in/h. The renderer ignores samples older than ten minutes. Leave it unset when only provider weather is available.

Set `motion` to a list of objects with a `label` and a binary sensor `entity` for each exterior location. Motion is distinct from indoor presence. Leave `health` unset unless you supply a compatible local health report. The starter kit includes no report generator. Choose a `server_label` and, optionally, a planned `future_host`. Only add trusted names. A sample older than six minutes is unavailable.

On a secure origin, choose **Start conversation** in Text to opt into hands-free follow-ups. You can also turn it on during a single voice turn. Each reply finishes before the next listen. End the session with **End conversation**, say “goodbye”, or leave the panel. Silence, loss of connection, a user change, eight turns or two minutes end the mode. No background listener is installed. For a single question, use the normal Ask button. The local check handles humidity, vehicle cable status, exterior motion, server, backup and summary questions. A question that needs the configured agent pauses follow-ups and waits for Send.

Choose **Why these highlights?** for a live breakdown of the top three findings, the observations behind them and their reported ages. Use Escape or Close to go back. Asking “Why these highlights?” also works locally. A missing signal is identified as unavailable.

After opening a configured Nest or vehicle shortcut, the dashboard shows the setting HA reports for up to two minutes. A new value with a newer report time displays an arrow. This can reflect an automation or another person. The card never claims your command succeeded. It drops this temporary view when dismissed, hidden, disconnected, remapped or opened by a different user. No history is written.

## Optional calendar

Set `agenda: household-agenda.svg` only after setting up a private agenda in My media. An authenticated viewer sees a 14-day grid beginning today in the calendar's time zone. Tap a day for full details. On narrow phones the grid shows dots with the list below. The card rechecks while visible and on return to the tab. It labels missing dates and shows the last refresh time. It parses text and dates from the static poster and never inserts SVG markup into the document. Calendar data is separate from the conversation requests. All HA users with access to My media may be able to see the poster.

The card expects a compatible data-schema 1 poster as parsed by `readAgenda` in `house-view.js`. No poster generator or Google Calendar sync is bundled. Leave `agenda` unset for an initial install. The Android client's local calendar feature is independent.

## How weather works

HA condition and available wind speed and bearing drive the scene. The renderer projects a fixed camera onto the photograph. Two triangles with estimated depth represent each surface. Drops and flakes stop at the first intersected triangle, fall behind the roofline or pass in front. Wind can carry precipitation across the frame and toward or away from the camera. Rain splashes and runs down shingles. Droplets leaving the eaves can hit a second, lower surface. Rings appear on paving. Snow settles at individual contact points, with lighter cover in sheltered areas. Wind changes preserve existing deposits. Fog moves slowly. Choose **Pause effects** for a still scene. To demonstrate both effects while keeping the reported conditions labeled, add `preview_weather: true` in the card YAML. Try rain and Try snow then run for 30 seconds, and Back to live ends a preview early. Unmapped homes get atmospheric effects until you trace surfaces.

Wind, elapsed time and condition are visual inputs. Snow cover is an illustration, never a measurement. Mixed rain and snow produces a lighter layer with both drops and flakes. Lightning causes no flashing. Missing weather and disconnection clear the effects. Reports dated more than two hours ago expire. A weather provider may update less frequently than an on-site sensor. Verify the displayed report time before relying on the scene.

## Example

```yaml
type: custom:house-view
title: My home
weather: weather.example
photo: front.jpg
facing: 180
first: climate.downstairs
first_label: Downstairs
second: climate.upstairs
second_label: Upstairs
controls: false
floors:
  - label: Main
    photo: main.png
    zone: first
    x: 48
    y: 62
  - label: Upper
    photo: upper.png
    zone: second
    x: 71
    y: 35
vehicle: sensor.ev_battery
vehicle_label: Electric car
charging: sensor.ev_charging
vehicle_photo: car.png
points:
  - entity: light.example
    x: 47
    y: 54
surfaces:
  - kind: roof
    points: [[27, 19], [58, 19], [66, 32], [21, 32]]
```

Replace example IDs and filenames with your own. Remove unused settings. Coordinates are percentages of the displayed frame from top left. The optional `day_photo`, `system` and `gpu` settings add a daylight scene and server readings. For a calibrated scene each patch can override its default depth with `depth: [250, 470]`. Use increasing values from 0 to 1500 in the same camera space across all patches.

## Verification

See [release checks](https://github.com/veritas2884/house-view/blob/main/DEVELOPING.md) for the automated tests. They use synthetic data. Verify the result with the intended account and screen in your own Home Assistant.
