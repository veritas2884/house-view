# Private display gateway

The HA card works independently. Native displays use one local gateway per household. The gateway holds the HA credential and loads the selected card settings. Its HA connection subscribes to specific entity IDs. It returns filtered snapshots and approved images over pinned TLS. Standard displays open the HA dashboard for a separate sign-in. Optional in-app controls use the gateway’s HA identity and a restricted set of device actions. A screen PIN never authenticates someone to HA.

## New household

1. Set up your own card using the parent guide. For a dry run, open the offline fictional home in a pilot app. No setup, real data or account is required for that sample.
2. Copy this directory into an owner-only folder outside source control or cloud sync. Use Python 3.12 or 3.13. Create a fresh virtual environment and install the pinned top-level dependencies.
3. Export just the card YAML on your computer. Run the wizard below in an interactive terminal. Use your private IPv4 address, the LAN origin of HA, your time zone and the dashboard path. The wizard verifies a weather source, checks configured photos and validates the selected pipeline when supplied. It stores settings and a dedicated non-admin HA token in separate local files with owner-only permissions. HA can grant broad rights even to a non-admin user. Use HTTPS to HA when available. HTTP on the LAN is unencrypted.
4. Run the service on a trusted, stable private address. Keep port 18473 off the internet. Use the host's access rules to limit which screens can reach it. No relay, port forwarding, cloud account or external messaging provider is required.
5. From a second terminal in that same folder, check readiness and invite each device separately. Save the randomly assigned device ID next to the screen name in your own private records. Open the resulting file on the intended device within ten minutes, enter the PIN in the app and delete the file. Keep the file and the PIN separate. Do not send either through chat or email. On TV, use the paired remote keyboard and the secure invitation field.

```sh
python3 -m venv .venv
.venv/bin/python -m pip install -r requirements.txt
.venv/bin/python -B setup_home.py
.venv/bin/python -B service.py
```

```sh
.venv/bin/python -B pairing.py check
.venv/bin/python -B pairing.py invite
.venv/bin/python -B pairing.py list
.venv/bin/python -B pairing.py revoke DEVICE_ID
```

## Access and operation

| Profile | Unlocked access |
| --- | --- |
| weather | Weather only, with a generic title |
| display | Weather, exterior, two configured zones and their humidity |
| household | All configured views, cutaways, health and assistant, with HA handoff for controls |

While locked a paired client can fetch weather only. Unpaired clients need a one-use invitation. Keys live in the Apple Keychain or encrypted Android storage. The device database stores hashes of invitations and device tokens and salted PIN verifiers. Five failed PIN attempts trigger a progressively longer cooldown. Idle sessions expire in three minutes. Clients clear the private view on lock and backgrounding. Server-side authorization checks cover images, questions, transcription and speech as well as the live stream. Revocation takes effect on the next authorization check, including the next stream refresh. Losing the HA connection invalidates all prior unlocks.

Current weather is reduced to condition, temperature and precomputed trajectories. Exterior geometry is never sent as a raw household file. Tracks use the first intersection with the same triangulated patches as the dashboard. Snow and splashes are visual approximations. Outdoor motion is not a room occupancy reading. The server card diagnoses stale telemetry as unknown. It cannot restart anything.

Voice is foreground-only. Ending a conversation discards pending transcription, answer and audio results. Starting a new question clears the prior spoken answer even if the new one fails. A model timeout leaves the local readings available while HA is connected. Configure a local HA pipeline with the expected STT and TTS engines. Verify the engines are local before enabling them. The gateway rechecks the selected pipeline and uses only the transcription or playback stage. The device plays the reply. Incoming audio stays in memory on the service. Apple records a temporary WAV and removes it after use. HA and its engines have their own retention policies. Local summaries, weather, climate, vehicle and server questions work without a model. For a household screen, “Is anyone home?” reports configured exterior motion and unavailable sensors. It cannot determine who is home or whether a room is occupied. Weather and display profiles have no motion readings or assistant access. General conversation agent forwarding requires a separate `agent_enabled` opt-in and a selected no-control conversation agent. For local-only operation leave that setting and the wall web lookup option off. The existing signed-in card has its own separate conversation settings.

Local incoming updates require both an explicit owner setting and a foreground household client opting in during that unlock. They use the existing live stream. Failed backups and charge-power faults can show a review prompt. A person must choose to hear an answer. Quiet hours start at 20:30 and end at 07:00 on weekdays or 08:45 on weekends in the configured zone. These updates do not trigger external notifications or phone calls.

## Optional shared display and in-app controls

Leave `native_clients` absent for the normal PIN requirement and separate HA sign-in. For a trusted physical display, first pair a household client. In the private gateway settings, map its saved display ID under `native_clients` to an object with its exact reserved `address` and independent Boolean flags `wall` and `controls`. Restart the gateway after backing it up. Never put live IDs, credentials or addresses in source control. The client key and source address are both required. Only authorize a screen whose physical users can share this access.

- Android wall mode uses `wall` for automatic entry and a foreground heartbeat. Losing HA invalidates the current session. An authorized wall can reopen once HA returns. Revoke the device to stop access, then remove the settings entry. Changing a PIN does not disable wall mode.
- For `controls`, also enable controls in the source card. The gateway discovers physical devices from the HA account’s registries. It exposes a filtered list of climate, vehicle, lock, shade, media, remote, cleaning, lighting, camera status and supported appliance functions. Unavailable devices are disabled. No arbitrary service, script, maintenance or notification endpoint is exposed. Integrations may contact their normal providers when a person confirms a change.
- `GET /v1/devices` issues short-lived opaque references. `POST /v1/review` validates a choice and rereads its current state. It never operates the device. `POST /v1/confirm` consumes that session’s single-use review within 30 seconds and checks the device state again. The app shows the resulting state report or an uncertain result. Review again if the report changed. Do not blindly retry an uncertain action. Voice questions have no action path.
- Optional `slot` and `quick` fields identify supported shortcuts in the existing device listing. The gateway maps configured thermostat entities and the exact registered cabin, front and rear lid functions of the selected vehicle. Labels do not determine capabilities. It only offers the ordinary cabin shortcut with the off preset. Each shortcut uses the same review and confirmation checks as the detailed list. A changed device or inconsistent review fails closed.
- The calendar lives only on the Android screen. This service neither requests nor relays calendar events.

### Optional wall features

These features default to off. Keep private settings on the gateway. Check the device registration, source address and physical access before enabling them. Camera recordings and media titles may be visible to anyone near the wall screen.

- To enable **Spotify** in the Android wall layout, set `card.stereo_player` to the exact Home Assistant media player entity for a Music Assistant group. The entity must be registered by Music Assistant, and the wall must have controls enabled. Pair the Spotify provider inside Music Assistant. Only the selected queue is controlled. This does not transfer playback from another Spotify device. Play, pause, track selection, volume, mute, shuffle and repeat use the same typed device review and confirmation checks as other controls.
- To enable **Find music**, add `music_requests: true` to that wall registration alongside `wall` and `controls`. Confirm the limited HA user can search Music Assistant and control the intended player. Only the gateway resolves the integration entry through the player registry. A local speech pipeline is required for the microphone. The typed search path works independently. Music terms go to Music Assistant and its providers. They do not enter the general assistant or web search.
- `POST /v1/music/search` accepts a query and a kind (track or playlist), and returns up to six display labels with single-use references. `POST /v1/music/select` accepts only a reference and an action (now or queue). The gateway binds the result to that wall session, stereo player and integration for 120 seconds. It sends an explicit play or add operation and never retries an uncertain result. New searches, camera alerts and session changes invalidate the previous choices. The two selection actions are blocked from 20:30 until 07:00 on weekdays or 08:45 on weekends in the configured time zone. Existing transport controls and other devices are unchanged.
- To enable cameras, set `cameras` on the selected wall registration to true. Define a top-level `wall_cameras` object keyed by `driveway`, `door` or `garage`. Each entry has an `entity` for the HA camera, an `entry` for the Protect config entry and a `sensors` list of objects with `key` (an event or binary sensor entity) and `kind` (vehicle, doorbell, motion, person, animal or package). Supply only the approved feeds. Use the doorbell ring event, not a general motion sensor. Test HA live video and recording access with the gateway account first.
- A second physical bell can use the existing door camera. Add a dedicated Home Assistant `input_button` with kind `doorbell` to the `door` sensors. Pulse it only from a validated second ring. Keep the native sensor. Both share the same 12-second alert cooldown. The helper timestamp also marks the recording history. Configure the second doorbell automation in your own Home Assistant.
- Each camera supports preview, live, events, clip and still requests. All require a current authorized session. The live stream contains consecutive JPEGs prefixed with four-byte unsigned big-endian lengths. History uses UTC epoch seconds, with a 24-hour limit. HA recorder retention and Protect recording coverage can differ. Video is read on demand in short segments. The gateway does not archive it. Vehicle or ring transitions send a foreground view change, independently of incoming conversation alerts.
- To enable public questions, set `world` to true only for the approved wall and set `search_bridge` to the private IPv4 address of a trusted local MCP bridge offering web_search and web_fetch on port 3020 at /mcp. Supply a separate encrypted systemd credential named `search` to the display service. Use a host-internal network for this HTTP connection. The app has no bridge or HA credentials. The bridge contacts external search or information providers. A public question can send its wording to those providers. The gateway filters common household and sensitive requests, but free text cannot be guaranteed free of private information. Do not dictate secrets. No calendar records, camera images, device telemetry or past transcript are attached. For general searches the gateway selects a short, complete excerpt from the existing results. The screen shows the source and check time separately. Speech uses the same answer text, without the attribution. When the available excerpts are clipped or a nearby exception is incomplete, the gateway tries another result or reports that it could not verify an answer. Lookup failures do not trigger a device action or an agent fallback.

## Optional systemd installation

`house-view.service` is for a separate, restricted Linux installation. It uses a dynamic identity, an isolated state directory, private device namespace, a memory ceiling, and private IPv4 ranges. It assumes root-owned, read-only application code in `/opt/house-view`, compatible dependencies under `runtime/`, owner-only settings in `/etc/house-view/settings.json` and a systemd host-encrypted credential named `ha` at `/etc/house-view/ha.cred`. Provision these privately on that machine. Do not put configuration or credentials in the release archive. Set `diagnostics` to true for the status-only stage file used by the remote wizard. After rotating the source credential, provision a fresh encrypted copy and restart only this unit.

On the operator computer, run `python3 remote.py SSH_ALIAS check`. The authenticated SSH helper uses a transient unit with the same dynamic identity, private networking and no HA credential. It checks the service stage, then the operator verifies the certificate from SSH against the private listener. The remote wizard accepts `list`, `invite` and `revoke` as well. Use this only with an existing trusted administrative SSH alias. The display needs no SSH access.

For a paired screen, run `python3 remote.py SSH_ALIAS change-pin` from the owner computer. Confirm the screen ID using the list command, then type a different 6–12 digit PIN twice in the hidden prompts. The old PIN stops working. A live session closes at its next authorization check. The screen keeps its device identity, and other paired devices are unaffected. This action has no public HTTP route. Revoke the device instead if the screen itself is missing.

The private TLS certificate lasts 360 days. Before expiry or an address change, stop the service, back up the state directory privately, rotate the key and certificate together, revoke old devices and re-pair with the new pin. To roll back an installation, stop and disable only this unit and remove its specific access rule if one was installed. Keep the previous configuration and state protected until verified. Removing the optional gateway leaves the HA card independent.

Run `python3 -B -m unittest discover` with the dependencies installed. It uses synthetic data and temporary credentials. For native interoperability tests see the client guide.

## Wall 2.0

Only paired household wall sessions receive visual cards. Weather and trends use the existing Home Assistant forecast and recorder. Camera answers draw on the same authorized 24-hour window and the same three slots as playback. The optional public question path supplies sports and headline fields. Speech and generated words have no authority to change a device.

The optional music queue requires a dedicated Music Assistant account filtered to just the configured stereo group. Use a custom role with the minimum queue scopes. On the gateway set `music_queue` with `entity` equal to the pinned stereo player, private IPv4 `host` and local `port`. Supply an encrypted systemd credential named `queue` holding JSON fields `group` and `token`. Rotate it before Music Assistant's token expiration. The local Music Assistant HTTP transport needs a trusted private segment. The wall receives only bounded labels and queue offsets. With no credential configuration, discovery and normal controls remain available. Remove the queue configuration and credential drop-in together to disable moves, then revoke the dedicated account.

A move requires a fresh matching revision, a contiguous range of upcoming manual entries and a matching order after dispatch. Music Assistant enforces the locked playback boundary at execution. Refresh after conflicts. Never replay an uncertain move automatically.

### Wall planning

The optional private card configuration field `departure` binds `door` to one lock entity and `device` to its Matter device registry ID. Verify both locally. Leaving Check is disabled without a match. The current household wall authorization, source address and control permission are required. Locking consumes a single review after one second and before ten seconds. A changed binding, changed state, interruption, future timestamp, absent reading or report at least five minutes old blocks the request. No unlock service is available through this route. The planning endpoint returns daily weather and charge readings only. It accepts no calendar input.

### Optional interactive house

For one approved wall, add `model: true` in its private native client policy alongside wall and control access. Supply a private gzip JSON file named `model.gz` through the service credential directory. Use three arrays of boxes in `levels` ordered lower, main and upper, another array in `vehicle`, an `anchors` array and a numeric `bearing` in degrees clockwise from north looking out. Each box uses two XYZ corners in feet plus a packed RGB integer. Each anchor uses a supported name, zero-based floor index and XYZ. Positive Y points toward the rear and positive Z points up. Keep the file outside any distributable bundle.

Optional `departure.car_home` identifies a local tracker. The projection exposes only a coarse status with a 30-minute cutoff. Missing and older values remain unknown. The model does not convey occupancy. Model retrieval requires an active, permitted household session and is marked no-store. Remove the model permission and restart the gateway to disable it.

### Optional read-only server dashboard

Only enable this for a trusted household wall. Viewer IDs and viewing history will be visible to people in the room. The feature is off by default. The deployment needs the existing local dashboard collector and an owner-managed relay host with previously authorized, pinned SSH aliases for both machines.

* Install `server_board.py` with `service.py`. Add `"server_board": true` to the chosen address-bound `native_clients` entry with wall, controls and model access. A configured health tile is required. Restart House View. Its private state directory will contain a mode 0600 Unix socket. No additional TCP listener is needed.
* Put `dash_relay.py` and `dash_source.py` together in an owner-only directory. Run `python3 -B dash_relay.py GATEWAY_ALIAS COLLECTOR_ALIAS` under a supervised owner process with restart backoff. Gateway connection requires access to the private socket. The connector drops its groups and privileges immediately after connecting. The example collector uses the unprivileged account house-view-collector and reads from /run/house-view-collector. Adapt those two defaults to your own local collector. Use only existing trusted administrative access. Do not add an unrestricted sudo rule, expose a dashboard endpoint or put SSH keys in this kit.
* The relay only handles snapshot, history and referenced JPEG reads while the panel is open. The server projects allowlisted fields before transfer. Requesters, client addresses, hardware IDs, alert subjects and bodies stay off the wall. Keep relay output logging disabled. The full website remains available for detailed diagnostics.
* For rollback, remove the opt-in, restart the gateway and stop the supervised relay. The original server summary remains available.
