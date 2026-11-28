# WMS Renderer for Android

The app can start an RF session through the Spring Boot backend and open
**User Directed Putaway** or **Inbound Shipment Receiving** from the **Inbound**
menu. Both use layouts stored in PostgreSQL. User Directed Putaway can look up
an LPN and submit a destination through the active RF session.

## Run on a USB-connected Zebra handheld

1. Start the Spring Boot LPN-entry pilot on your development computer. Import
   `05_open_putaway/response.json` once if the local database is empty. Use
   the version ID printed by the backend. See the [backend setup](../README.md).
2. Install Flutter 3.38.9 and its Android toolchain on that computer. Connect
   the handheld with USB debugging enabled and run these commands from `mobile/`.

   ```bash
   adb devices
   adb reverse tcp:8080 tcp:8080
   flutter pub get
   flutter run --dart-define=WMS_BASE_URL=http://127.0.0.1:8080
   ```

3. In the app, enter the backend URL and Spring Boot development credentials.
   Enter the saved version and choose **Load screen** to open the LPN preview.

For an Android emulator, use `http://10.0.2.2:8080` as the backend URL.
Cleartext HTTP is a debug-build option for development. Use HTTPS with a
trusted certificate for a remotely hosted backend.

If you have the debug APK, you can install it without Flutter on the
workstation. With the development backend running and the handheld connected,
run `adb install -r /path/to/wms-renderer-rf-debug.apk` followed by
`adb reverse tcp:8080 tcp:8080`. Open **WMS Renderer** and enter
`http://127.0.0.1:8080` as the backend URL.

## Test RF Inbound navigation

1. Enable [mock RF sessions](../docs/rf-session-mock.md) to test locally. To
   connect to Oracle, configure the backend for [Oracle TEST3 RF startup](../docs/rf-session-oracle-test.md).
2. Enter the Spring Boot backend URL and application login, then tap
   **Start RF session**. Oracle credentials are configured on the backend.
3. If Oracle warns that another RF session will end, tap **Yes, replace session**
   only if you intend to end it. **Leave existing session alone** closes the
   pending app session without sending a confirmation.
4. Choose **Inbound**, then **User Directed Putaway** or **Inbound Shipment
   Receiving**. The receiving screen starts at **Dock** and shows **Shipment**,
   **Trailer**, the read-only **Shpmt Type**, and the required **LPN** field.
   Flyway installs the receiving layout when the updated backend starts.
5. In User Directed Putaway, scan an LPN or type it and press Enter. The next
   screen displays the LPN details and focuses **Locn**. Scan or enter the
   destination to submit the move. Mock mode records a simulated move. In
   TEST3, the captured response returns to LPN entry and the destination can
   be verified in Oracle WMS.
   **Close app session** clears the app's session on the backend. Oracle logout
   is handled separately in Oracle WMS.

## Configure DataWedge and test a scan

1. Create a DataWedge profile associated with Android package
   `com.wms.platform.wms_renderer` and all its activities.
2. Enable **Barcode input** and **Keystroke output**. In Keystroke output's
   Basic Data Formatting, enable **Send ENTER key**. Where offered, configure
   Enter as a key event. This pilot receives keystrokes through the focused field.
3. Use **Load screen** to verify the scanner with the saved LPN preview. The
   value should appear in uppercase and display **Input accepted locally.**
   Try a second scan and confirm it replaces the selected value. A blank or
   overlong value should show an error. The RF session uses the same keystrokes
   for LPN lookup and location submission.

## Verification commands

```bash
flutter analyze
flutter test
flutter build apk --debug
```

The test suite covers RF startup, explicit replacement, CSRF, Inbound
navigation, session close, configuration fetch, rendering, Enter suffix,
validation, and focus behavior.
Run the acceptance steps on your Zebra model to verify the physical trigger
and DataWedge profile.

To run the live smoke test against a running development backend, set
`WMS_SMOKE_BASE_URL`, `WMS_SMOKE_PASSWORD`, and optionally
`WMS_SMOKE_VERSION` and `WMS_SMOKE_USERNAME`. Then run
`flutter test test/live_pilot_test.dart`. The test loads the saved configuration
over HTTP, renders it, and sends simulated scanner input.
