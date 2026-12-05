# Stillframe

Stillframe sends and manages photos on existing Frameo frames. It pairs with a friend code and uses Frameo’s encrypted relay. Keep the Frameo software running on the frame.

## Stillframe Web

With Go 1.26 or later installed, run this from the Stillframe project directory:

```powershell
cd transport
go run -buildvcs=false ./cmd/stillframe-web
```

Open [Stillframe Web](http://127.0.0.1:8787) in your browser. Pair a frame using its **Add friend** code, then choose or drop up to 30 photos, add an optional caption, and send. The browser converts supported images to JPEG with a maximum long edge of 2560 pixels. In **Frame gallery**, request photo access to view and download originals. Request management access to display or delete photos. The frame owner approves these requests on the frame.

The server must be running while you use the browser and needs internet access to reach Frameo’s relay. Pairings are saved separately from the mobile app in `Stillframe Web/frames.json` under your user configuration directory (on Windows, `%AppData%`). Use `-port` to change the local port or `-config` to choose a different pairing file.

To open Stillframe from a phone on the same trusted Wi-Fi, start the server with `-lan-ip` set to the server’s private IPv4 address and open `http://<that-address>:8787`. Set `STILLFRAME_WEB_PASSWORD` to a unique password of at least 20 characters and sign in as `stillframe`, or pass `-lan-no-password` to allow anyone on the permitted LAN to use the app. Wi-Fi access uses HTTP.

## Install and send

1. Install the APK on an Android 9 or later phone. The package targets ARM64 phones and x86-64 emulators.
2. Tap **Add friend** on your Frameo frame. In Stillframe, tap **Pair a frame** and choose **Scan QR code**, or enter the displayed friend code. You can also choose **Import from Frameo** and paste an invitation or friend code from Frameo’s **Connected frames** menu. When sharing invitation text on Android, choose **Stillframe** to fill the pairing form. Tap **Pair frame** to finish. Both names are optional, and **Frame settings** in the frame picker lets you edit them later.
3. From the frame’s gallery, tap **Add photos** or share images to Stillframe from an Android gallery. In the draft, tap a thumbnail to preview it, add a caption for the batch, or choose to fit each whole photo. Use the frame picker to choose the destination.
4. Tap the **Send** button at the bottom of the screen. Stillframe reports success when the frame acknowledges receipt. If a transfer ends before confirmation, check the frame before retrying the remaining photos.

You can select up to 30 photos at a time. The app converts images to JPEG with a maximum long edge of 2560 pixels and removes the original file metadata. The paired frame and the phone both need an internet connection. Pairing credentials are stored in private app storage and are lost when you clear app data or uninstall. The frame owner can revoke a pairing from the frame’s friend list.

## Browse and manage frame photos

1. Select a frame in the frame picker to show its gallery. Use the refresh button to reload photos and permissions.
2. Tap **Request photo access** and approve the request on the frame. Open a photo to preview it. **Download** saves the original stored file to the Android location you choose.
3. Tap **Request management access** and approve management on the frame to unlock display, hide, and delete controls.
4. Open a visible photo and tap **Display on frame** to send a display request. To permanently remove a photo, open **More photo actions**, choose **Delete photo**, and confirm.

Tap **Select** or press and hold a photo to start selecting several photos. **Download** saves the selected originals to a folder you choose. **Hide** removes the selected photos from the slideshow, and **Show** brings them back. **Delete** asks you to confirm the number of photos and the frame.

Stillframe keeps a bounded cache of gallery previews on your phone. The grid and full-screen viewer reuse those previews while Gallery checks the current photo list and permissions with the frame.

## Build from source

Use JDK 17 or later, Gradle 8.10.2, Android SDK 35, Android NDK 28.2.13676358, and Go 1.26 or later. Set `ANDROID_HOME` and `ANDROID_NDK_HOME`. Put `gomobile` and `gobind` on `PATH`.

```powershell
go install golang.org/x/mobile/cmd/gomobile@v0.0.0-20261117202452-47699113848a
go install golang.org/x/mobile/cmd/gobind@v0.0.0-20261117202452-47699113848a
New-Item -ItemType Directory -Force app/libs
Push-Location transport
go test ./...
gomobile bind -trimpath '-target=android/arm64,android/amd64' -androidapi 28 -o ../app/libs/transport.aar ./mobile
Pop-Location
gradle :app:assembleDebug
```

The APK is built at `app/build/outputs/apk/debug/app-debug.apk`. Android Studio can open this directory as a Gradle project after you generate `app/libs/transport.aar`.

## CI and Android releases

GitHub Actions runs the Go tests and builds and lints Android on pushes to `main` and pull requests. Successful builds on `main` save an APK for the release workflow.

Bump the Android version, push the commit to `main`, and wait for CI to pass. Tag that commit and run **Publish Android release** on `main`. The workflow takes the APK from the tagged commit’s CI run, signs it with the keystore stored in the `STILLFRAME_ANDROID_KEYSTORE` Actions secret, and verifies the certificate, package version, and absence of home directory paths before publishing the APK and its SHA-256 checksum.

```powershell
$tag = 'v1.6.2' # Use the version being released.
git tag -a $tag -m "Stillframe $tag"
git push origin $tag
gh workflow run release-android.yml --ref main -f "tag=$tag"
```

## License

The Stillframe software is licensed under the [GNU General Public License, version 3](LICENSE) (`GPL-3.0-only`). Third-party components retain their own licenses. See the [transport notices](transport/NOTICE), [Go dependency licenses](transport/DEPENDENCY-LICENSES), and [ZXing notices](app/src/main/assets/third-party/ZXing-NOTICE.txt). The source for each Android release is available from its matching Git tag.

## Transport

Stillframe uses the [Unframeo](https://github.com/borje/unframeo/tree/149f60b5ac7702f2cbb0761185b0d49a7431bf3f) protocol code from commit `149f60b5ac7702f2cbb0761185b0d49a7431bf3f`. The vendored protocol packages are in `transport/internal`, and the Android binding is in `transport/mobile`. The binding opens one relay session per sender. The vendored code waits for the cancellation watcher to stop before returning a live connection and accepts both reply headers observed on Frameo devices. See the [GPL-3.0-or-later license text](transport/LICENSE) and [upstream notices](transport/NOTICE). This is an unofficial client and compatibility can change if Frameo updates its protocol or relay.
