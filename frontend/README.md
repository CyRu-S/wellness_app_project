# Mr_Care frontend

The client uses Expo SDK 58, React Native, React Navigation, and Redux Toolkit. The same app supports Android and the web, including an installable PWA.

## Start development

Use Node.js 22.13 or later. Start the backend first, then run these commands from `frontend/`:

```powershell
npm ci
npm run web
```

For a phone, copy `.env.example` to `.env.local` if you do not already have local settings. Set the addresses for your environment:

```dotenv
EXPO_PUBLIC_WEB_API_URL=http://localhost:8080/api
EXPO_PUBLIC_MOBILE_API_URL=http://YOUR-COMPUTER-LAN-IP:8080/api
```

Addresses must end in `/api`. Android emulators can use `http://10.0.2.2:8080/api`. `EXPO_PUBLIC_API_URL` is an optional shared fallback. Restart Expo after changing environment values. Your phone and computer need to share a network, with API port 8080 and Metro port 8081 reachable.

## Android development

Use a development client compatible with the project's Expo SDK and native modules. Remote push requires a native build. With Android SDK tools and a device/emulator available, run `npm run android`.

Alternatively, configure the EAS project's `development` environment, then build and install a development APK:

```powershell
npx eas-cli login
npx eas-cli build --platform android --profile development
npm start -- --clear
```

The development APK connects to Metro. Rebuild it after changing native modules, plugins, or Firebase settings. Restarting Metro cannot supply a missing native module. Expo Go cannot verify remote push delivery.

## Android push setup

1. Use the existing Expo project or initialize your own with `npx eas-cli init`. Set `EXPO_PUBLIC_EAS_PROJECT_ID` and, if needed, `EXPO_OWNER` for that project.
2. Register Firebase's Android app with package `com.wellnessapp.mobile`. Save its Android client configuration as ignored `frontend/google-services.json`, or provide `GOOGLE_SERVICES_JSON` as an EAS **file** variable in the selected build environment.
3. Upload the separate FCM v1 service-account credential through `npx eas-cli credentials --platform android`. Never bundle that private credential. The root `.easignore` includes local Firebase client configuration for CLI uploads; Git/CI builds need the EAS file variable.
4. Enable backend `PUSH_ENABLED=true` and `SCHEDULERS_ENABLED=true`. If Expo push access-token security is enabled, set `EXPO_ACCESS_TOKEN` only on the backend.
5. Build and install the app. Sign in, enable phone notifications in notification settings, and send a test. Background the app and confirm delivery and the destination opened by tapping it.

## Release builds

Configure the selected EAS environment with a public HTTPS `EXPO_PUBLIC_MOBILE_API_URL` ending in `/api`, the Expo project ID, and Firebase client configuration. Local `.env.local` is excluded from cloud uploads. Preview and production reject local or insecure API URLs.

```powershell
npx eas-cli build --platform android --profile preview
npx eas-cli build --platform android --profile production
```

Preview produces an APK that runs without Metro; production produces a Google Play app bundle. Check backend health, sign-in, email verification/reset, photo uploads, and notifications on an installed build before distributing it.

## Web/PWA build

Follow the [client rollout and rollback checklist](../docs/operations/index.html#clients). Validate the installed Android app and iPhone PWA against the new backend first. Keep the existing API hostname. Database and Storage credentials belong only on the server.

From `frontend/`:

```powershell
$env:EXPO_PUBLIC_WEB_API_URL = 'https://YOUR-BACKEND-HOST/api'
npm run build:web
npm run verify:pwa
```

Host `dist/` at the root of an HTTPS static site. Add the exact site origin, without a trailing slash, to backend `PWA_ALLOWED_ORIGINS`. The export includes `_headers` and `_redirects`; configure equivalent rules on hosts that do not support them. Rewrite app navigation to `index.html` while preserving static files and API routes. Serve the service worker without long-term caching and the manifest as `application/manifest+json`.

For browser notifications, run `node scripts/generate-vapid-keys.mjs` once and configure the backend settings described in its README. Retain the key pair and keep the private key on the backend. On iPhone/iPad, web push requires iOS/iPadOS 16.4 or later and installation through Safari's **Add to Home Screen**. Launch the installed app before enabling notifications.

Visited pages can use cached data offline. Sign-in, uploads, saving changes, and fresh server data require connectivity. The operating system may evict browser storage.

## Checks and troubleshooting

```powershell
npm run lint
npm test
```

- API unreachable on a phone: check the configured URL, current computer LAN address, and firewall access.
- Missing native module: install a freshly built development client.
- Push failure: check Firebase package matching, Expo credentials, backend flags, and device permissions.
- Browser request failure: check HTTPS and allowed origins. Browser camera access needs HTTPS or localhost.

Font attribution and license text are preserved in `assets/fonts/`.
