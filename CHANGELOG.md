# Changelog

## Unreleased (GC 4.3.0 auth, UI API 1.14.0 parity)

- Sign-out has two tiers again. **Sign out** ends the QQQ server session and wipes this device's credentials, cookie, metadata and screens. **Sign out of company** (switch account) also ends the identity-provider session in the browser so the next person must sign in from scratch; it is offered where the host enables it and the server supports provider logout (the scanner, including its device-approval screen). PR 27 had put both behind one **Sign out**; its provider end-session flow and `max_age=0` with `prompt=login` on every sign-in are unchanged.
- A server sign-out failure is no longer shown as a clean sign-out. The device is still fully signed out, but the screen says "Server sign-out could not be confirmed" in the error color with the HTTP status, and `QViewModel.logoutWarning` is set. 401 (session already gone) counts as signed out; a 200 must say `status: LOGGED_OUT` when it names a status.
- The client reads Core's `LogoutResponseV1` (`status`, `endSessionUrl`, `nativeLogoutData`). When company sign-out returns no `nativeLogoutData`, the browser step falls back to the provider's discovered `end_session_endpoint`; a returned `endSessionUrl` must be https (or loopback http) and match it.
- Every `POST`/`PUT`/`PATCH`/`DELETE` to the QQQ server sends `X-QQQ-CSRF: 1` for Core's CSRF guard.
- Gradle dependency locking is on for every configuration of every project, the plugin classpath and settings, in strict mode: a locked configuration without lock state fails the build. The Maven publishing plugin now resolves on the locked root plugin classpath. The lock files are committed (K22-REPO-09); see `docs/DEPENDENCY-DECISIONS.md` for the update command, used in a dependency-update change only.
- A response that arrives after sign-out, or after another operator signs in, can no longer bring back or overwrite a session cookie: a `Set-Cookie: sessionUUID` is accepted only while the session lifetime and credential its request was sent with are still current.
- The stored operator session and display name are encrypted at rest with AES-256-GCM under a non-exportable Android Keystore key. Plaintext values from earlier versions are migrated on first read and removed; sign-out removes session and name in one write and leaves device enrollment untouched.
- Logout confirmation is strict: only `status: LOGGED_OUT`, HTTP 401, or an empty 200/204 from a server before UI API 1.14.0 count as signed out. Any other status, any other 2xx, and a malformed or oversized body are reported as unconfirmed, and provider logout material is never returned from them.
- Legacy Auth0 servers follow the same two tiers: ordinary **Sign out** never opens the Auth0 logout page; **Sign out of company** (host opt-in) opens it only after the QQQ server confirmed sign-out.

## 1.0.4 (versionCode 6)

- Loading the server's metadata no longer fails with "Error loading QInstance: timeout" on a handheld. The metadata response is about 1.7 MB and takes the server 4 to 8 seconds to build, and the default 10 second read timeout expired. That one call now allows 60 seconds; every other call keeps its short timeout. A timeout now reads "Timed out after 60.0s loading the server's metadata from <server>/qqq/v1/metaData".
- Sign-out now also ends the identity-provider session in the browser when the server supports it (the same flow as "Sign out of company", now behind the single **Sign out** action), and every browser sign-in sends `max_age=0` next to `prompt=login`. Before, ordinary Sign out cleared only the QQQ session, so the provider session left in the browser silently signed the same person straight back in on the next sign-in. Servers without provider logout still get local plus QQQ sign-out. Stored-session restore after sign-out was checked and is not a cause (test added).
- Includes 1.0.3 (versionCode 5): string widget icons and summary-only help content from current QQQ core are accepted. (PR 24)

## 1.0.2 (versionCode 4), candidate

Not yet built, signed, tagged or published (prepared 2026-11-06). Supersedes the unpublished signed 1.0.1 (versionCode 3) candidate and updates it in place with the same permanent signer.

- Company sign-out now completes: the provider logout request runs before the scanner host ends its device session, so the browser end-session page opens. Previously the device-session end ran first, removed the QQQ session server-side, and `nativeLogoutData` was never returned; observed on the MC9400 with the production APK against the real Authentik server. (PR 17)
- The signed-in user's name is shown after browser (OAuth) sign-in instead of a blank current user. (PR 17)
- The scanner host reports the installed app and OS version on every session heartbeat, so scan receipts show the new version after an in-place update. Effective with mobile-scanners server 1.6.0; older servers ignore the keys. (PR 18)

## Unreleased

- Add the QQQ Mobile scanner host for metadata-defined native apps and processes.
- Add administrator-approved device enrollment and Zebra DataWedge single-barcode capture.
- Add table-backed login, current QQQ HttpOnly session handling, and server-side logout.
- Preserve pending scan identity for explicit retry and require a matching server acknowledgment.
- Add scanner APK/test/lint CI and an optional emulator workflow alongside managed library CI.
