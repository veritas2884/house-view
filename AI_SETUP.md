# Install House View with a local AI assistant

The first milestone is one read-only weather card on a new dashboard in the recipient’s own Home Assistant. The card uses the current HA session. It needs no separate service, developer account, long-lived token or port forwarding.

## Prompt for the homeowner

> Help me install House View locally. Read AI_SETUP.md and README.md, check my Home Assistant setup, then make a separate read-only dashboard using my weather and a photo I choose. Keep my current dashboards intact. Use your authorized local tools and walk me through anything only I can do. Verify it after a reload and tell me how to undo the installation.

## First session for the assistant

1. **Check the environment.** Use only the homeowner’s authorized local access. Identify how they manage Home Assistant, whether dashboard resources use the UI or YAML, and how to back up the files you will touch. If HA is missing, ask where they want to host it before installing anything. If access is missing, provide the exact UI steps. Have them sign in locally. Keep credentials, state dumps, real images and generated YAML out of chats, commits and public folders.
2. **Get the card.** From the [latest release](https://github.com/veritas2884/house-view/releases/latest), download **House-View-Setup.zip** and **SHA256SUMS.txt** from the same version. Compare the SHA-256 digest with the matching entry before extraction. In a source checkout, the root `house-view.js` is already built. No compilation, package manager, gateway or native app is needed. Review this module before installing it into a signed-in browser. To try the sample home offline, open **Try House View.html** from the extracted release.
3. **Choose inputs.** Find a working `weather.*` entity in Developer tools → States. Confirm a current condition and temperature. Have the homeowner choose a straight-on exterior JPEG, PNG or WebP up to 12 MiB, ideally 16:9. Use a simple filename such as `front.jpg`. Upload it to the top level of **Media → My media** in HA. Remove location metadata first. Other authorized HA users may see this media. If the photo is pending, the source checkout and release ZIP include a fictional sample at `site/sycamore.png` that you can copy into My media with permission. Never invent real readings.
4. **Install one resource.** Check for an existing House View module and resource. Back up any existing version and record the previous URL. Copy only `house-view.js` into the HA configuration directory under `www/`. Its contents are served without authentication. If you created that folder, coordinate a restart with the homeowner. Use Settings → Dashboards → menu → Resources and add or update one **JavaScript module** at `/local/house-view.js?v=414`. YAML-managed installations should update the existing resources list instead. Keep other resources intact. Reload the frontend. See [Home Assistant resource registration](https://contributors.home-assistant.io/frontend/custom-ui/resources/).
5. **Add a separate dashboard.** Create a new dashboard with a blank view and restrict access as the homeowner requests. Leave the current default alone. Use Edit dashboard → Add card → Manual. Paste the output of **Set up House View.html** from the ZIP or adapt this example. Replace both example values with verified inputs.

```yaml
type: custom:house-view
title: My home
controls: false
photo: front.jpg
weather: weather.example
```

6. **Verify.** Reload as the intended viewer. Check the photo, temperature, units and condition against HA. Open the card editor to trace roof surfaces and place light markers. Add selected thermostats, vehicle readings or other sensors only after the baseline works. Compare displayed values to HA without operating devices. Test the layout on the intended screen. Report what you checked, what remains unverified and what the homeowner should do next.
7. **Leave other features off.** Device control, cameras, calendars, voice, external lookups, native clients and the optional gateway are separate choices. For a requested native installation, review [gateway setup](gateway/README.md) and [client builds](clients/README.md) before proceeding. Use a local private configuration outside the repository. No hosted dashboard or public endpoint is required.

## If the first card fails

- **Custom element missing** — Check that the module URL returns JavaScript and the resource appears once. Refresh the browser and update the version query when replacing an older file. Check HA safe mode.
- **Photo missing** — Check filename case, format, file size and the signed-in viewer’s access to the local media library. Keep the image out of `www`.
- **Weather missing** — Confirm the exact entity, availability and report time. Reports older than two hours expire in the card.
- **Rollback** — Remove just the new card or dashboard. Restore previous module files and resource entries if upgraded. Remove a new resource, module or sample image only if nothing else uses it. Reload and verify that the original dashboard works.
