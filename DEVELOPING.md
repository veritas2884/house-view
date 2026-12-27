# Release checks

Use a clean source checkout. Keep real home configuration, pairing files, signing keys, artwork and generated card YAML outside it. The shared rendering and sample readings are fictional. Install Python 3.12, the dependencies in `gateway/requirements.txt`, pytest and pytest-asyncio in a disposable environment. The browser tests use Node, playwright-core and a local Chromium browser. Set `CHROME_PATH` to that executable and `PYTHON` to the Python interpreter with PyYAML.

~~~sh
python3 -B tools/release.py
python3 -B tests/release_check.py
node tests/config.cjs
node tests/browser.cjs
node test.cjs
node test_insights.cjs
python3 -B -m pytest -q gateway clients/tests
~~~

Release packaging uses the Git index to select files. Review the index and working tree and test the committed version from a fresh clone. Scan all history, source, generated files and the extracted archive for credentials and private information. Run [native interoperability checks](clients/README.md#offline-interoperability) if changing clients or the gateway. Publish `House-View-Setup.zip` and `SHA256SUMS.txt` as release assets for the tested commit. Verify both downloads in a signed-out session. Confirm the checksum and open both offline pages from the extracted ZIP.

## Optional demo deployment

Only `build/public` is the static simulation and local configuration wizard. The builder rejects unexpected files in this folder. The site includes no runtime credentials or live Home Assistant connection. Search directives discourage indexing. Anyone with its address can open it.

Keep the deployment independent of incoming contributions. The supplied Wrangler configuration has no domain or public preview. Use a separate local configuration for an authorized domain. Deploy only the reviewed public folder. Verify the noindex and content security headers, signed-out release links and the setup wizard. Keep the setup archive on GitHub.
