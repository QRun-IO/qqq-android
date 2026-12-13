# Scanner authentication

The server selects the login provider through the versioned QQQ UI API. `TABLE_BASED` uses the native username/password form. `OAUTH2` uses the organization's external browser only when the server explicitly advertises the supported native session flow. This supports Authentik without embedding an Authentik URL or client secret in a customer-specific APK. Unknown providers and unsupported flows show a configuration message; OAuth cancellation never falls back to a local password form.

The shared scanner APK accepts only `TABLE_BASED` and the API 1.10 `OAUTH2` flow described here. Legacy `AUTH0` support belongs to the shared library and sample host; the scanner rejects that metadata before opening a browser. Its unused Auth0 manifest placeholders do not configure a customer login. Legacy callback lifecycle tests do not establish a live Auth0 provider round trip. This matches the [README's scanner support scope](../README.md).

## Native browser contract

Before opening a browser, the updated client requires UI API `>=1.10.0 <2.0.0`, both `nativeSessionLogin` and `nativeSessionNonceValidation` features, and this typed descriptor in `/qqq/v1/metaData/authentication`. Missing or unknown nonce policy is unsupported; there is no legacy browser-login downgrade. TABLE sign-in is unchanged:

```json
{
  "type": "OAUTH2",
  "name": "organization",
  "values": {
    "clientId": "server-exchanged-client",
    "scopes": "openid profile email",
    "nativeSessionLogin": {
      "flow": "AUTHORIZATION_CODE_PKCE_SESSION",
      "codeChallengeMethod": "S256",
      "prompt": "login",
      "nonceValidation": "REQUIRED",
      "issuer": "https://identity.example/application/o/company/",
      "discoveryUrl": "https://identity.example/application/o/company/.well-known/openid-configuration",
      "redirectUris": ["io.qrun.mobile.scanner.oauth://callback/oauth2redirect"]
    }
  }
}
```

Values above are illustrative. The actual server advertises its issuer, discovery URL, client and scopes. In Authentik global issuer mode, `issuer` may be the host root while `discoveryUrl` remains under the application path. The client does not guess either value. Server, issuer, discovery and discovered authorization/token endpoints require HTTPS for this flow, including on debug builds. Existing local TABLE_BASED testing may still use its debug HTTP policy.

AppAuth 0.11.1 opens an external browser with authorization code, query response mode, random state and nonce, S256 PKCE, and the advertised `prompt=login` policy. Missing or other prompt policies are unsupported. This asks the provider to authenticate the operator again; provider behavior must be qualified rather than assuming the request prevents silent SSO reuse. The client validates the discovery issuer and exact callback, then submits `authenticationFlow`, `code`, `codeVerifier`, `redirectUri` and `expectedNonce` to the existing `/qqq/v1/manageSession`. QQQ exchanges the code using its server-held secret and establishes its normal session only after the configured token/nonce checks. The optional `nativeClientId` metadata describes a separate public-client bearer flow and is never substituted in this stored-session exchange.

The nonce comes only from the original in-memory pending attempt, never from callback input. It must be 16–512 unpadded base64url characters (`A–Z`, `a–z`, `0–9`, `_`, `-`). The captured nonce policy is part of the attempt binding. A missing/mismatched callback request nonce consumes and rejects that attempt; server rejection never triggers a retry without `expectedNonce`. Other authentication DTO uses omit this optional field. The client does not receive an ID token during login and does not validate its claims itself: the advertised server policy must validate the authenticated token-endpoint response and expected nonce before creating a principal/session. Actual server/provider nonce enforcement remains a separate acceptance gate; earlier fixture evidence with `nonceValidationTested:false` is not upgraded by these client changes.

## Deployment setup

An administrator must configure the native session descriptor in QQQ and register the exact corresponding callback in the existing identity provider's allowed redirect list:

| Installed package | Callback |
| --- | --- |
| Normal scanner | `io.qrun.mobile.scanner.oauth://callback/oauth2redirect` |
| Isolated E2E scanner | `io.qrun.mobile.scanner.e2e.oauth://callback/oauth2redirect` |

Each customer uses the shared normal callback; branding remains server-driven. Register only packages actually deployed. Do not use wildcards or Authentik's first-use redirect registration. The provider must permit authorization code with S256 PKCE for the configured server-exchanged client. Keep its secret in existing server secret management, never in APK resources, client metadata or documentation. Do not register the E2E callback on production merely to run tests.

## Lifecycle and privacy

The pending attempt is kept in memory and bound to server, provider metadata, client, scopes, prompt and callback. Rotation preserves it; process death requires starting again. Attempts expire after five minutes and are consumed once. Server change, logout, cancellation and reset invalidate the attempt. A late exchange cookie is never automatically adopted by the HTTP interceptor. If an abandoned response provides a new session identifier, the client attempts a bounded logout at its original server without replacing the current session. If a network failure prevents receiving that identifier, server expiry remains the recovery boundary.

Provider callback URLs, authorization codes, verifiers and raw errors are not shown in diagnostics. App sign-out ends the QQQ session. The browser's identity-provider SSO session may remain; global provider logout is not implied by this contract.

Password and legacy Auth0 flows also bind each attempt and provisional cookie to
its initiating server, metadata and generation. A response cannot restore a
signed-out operator or replace a later operator after a server change. The
repository returns provisional session results: custom callers must validate
their pending attempt before explicitly adopting the session. Repeated logout
effects share one logical sign-out; local credentials are cleared independently
of bounded server revocation and the browser provider's outcome.

The fresh-login prompt is a request to the provider, not cryptographic proof of a newly validated `auth_time`. Before shared-handheld deployment, test with the prior operator still signed into the browser: the next login must require authentication, allow the next operator to identify themselves, and attribute subsequent scans to that operator. Custom provider flows or upstream SSO may affect this behavior and require provider configuration; this client change does not modify them.

## Two-tier sign-out (UI API 1.14.0 parity)

Sign-out has two tiers, matching Core's unified auth contract (`POST /qqq/v1/logout`, `LogoutResponseV1`):

1. **Sign out** (app sign-out) ends the QQQ server session with `POST /qqq/v1/logout` and wipes this device's credentials, stored session and user name, the session cookie, loaded metadata, the active process and private navigation. The identity-provider session in the browser is left alone; every interactive sign-in still sends `prompt=login` and `max_age=0`, so the next sign-in must authenticate again even when the provider keeps its browser session.
2. **Sign out of company** (switch account) does all of tier 1 and then ends the identity-provider session in the browser, so the next operator signs in from scratch. It is offered in Account (and on the scanner's device-approval screen) only when the host enables `LocalCompanySignOutEnabled` (the scanner does; other library hosts default to off) and the server advertises API1.10 or later within major1, feature `nativeSessionLogout`, and OAuth2 metadata `nativeSessionLogout` with flow `OIDC_RP_INITIATED_LOGOUT` and `postLogoutRedirectUris`. The confirmation explains that company sign-out may affect other applications in the browser.

From 1.0.4 until this change, PR 27 had folded tier 2 into the single **Sign out** action; the separate action is back, and PR 27's provider end-session and `max_age=0` mechanics are unchanged. Legacy Auth0 servers follow the same two tiers (B-9): ordinary **Sign out** never opens the Auth0 logout page; **Sign out of company** is offered under the same `LocalCompanySignOutEnabled` opt-in and opens the Auth0 logout only after the awaited QQQ server logout was confirmed, never concurrently with it.

**Server failures are never hidden.** Core answers `{"status":"LOGGED_OUT"}` only after it invalidated the session; a failed invalidation is a 5xx. The client always finishes the local wipe, but when the server answers with an error other than 401, a 200 naming another status, or no answer within 3 seconds, the sign-out screen shows "Signed out on this device. Server sign-out could not be confirmed. ..." in the error color with the HTTP status (never the response body), and `QViewModel.logoutWarning` is set. A 401 means the server no longer holds the session and counts as signed out. A company sign-out whose server step failed never opens the provider browser.

**Response parsing (strict, B-7).** The client reads Core's `LogoutResponseV1` (`status`, `endSessionUrl`, `nativeLogoutData`; null fields omitted, unknown fields ignored). A sign-out is confirmed only by `status: LOGGED_OUT`, by HTTP 401, or, from a server advertising a UI API before 1.14.0 (which omit `status` and `endSessionUrl`), by an empty 200/204 or a well-formed object without `status`. Any other explicit status, any 2xx other than 200/204, a 1.14.0+ body without `status`, and a malformed, non-object, non-UTF-8 or over-64 KiB body are unconfirmed; provider logout material is never returned from an unconfirmed response.

**End-session URL.** With `nativeLogoutData` the client uses its validated `endSessionEndpoint` and `idTokenHint` exactly as before. Without it (for example an older session with no retained provider material), the client falls back to the OIDC discovery `end_session_endpoint` of the bound issuer, sending `client_id` and the registered `post_logout_redirect_uri` with an AppAuth-generated `state` and no ID-token hint. Core's `endSessionUrl`, when present, must be a browser-safe URL (`https`, or `http` only on a loopback host; no user-info; see `isSafeLogoutBrowserUrl`) that names the same endpoint (scheme, host, port, path) as discovery, otherwise no browser opens and the screen reports that company sign-out did not complete. The client does not send Core's 1.14.0 top-level `postLogoutRedirectUri`: Core accepts only https/loopback callbacks there and would refuse the app's custom-scheme callback with 400 without invalidating anything.

**CSRF.** Every `POST`, `PUT`, `PATCH` and `DELETE` from the shared repository and from the scanner host's device, mobile-session and record-file clients carries `X-QQQ-CSRF: 1` (`CsrfHeaderInterceptor`), next to the exact request `Origin` (`SameOriginInterceptor`), for Core's `QJavalinCsrfGuard`. Core checks `Origin` before the header, so a proxy that rewrites the host must forward `X-Forwarded-Host`.

**Operator A to operator B.** After either tier, nothing of operator A remains for operator B: the stored session and user name are cleared in preferences in one write, the repository ends that server's session generation (a late response from A's requests can neither restore A's cookie nor overwrite B's, B-4), ViewModel identity, metadata, session and process state are reset, and private navigation returns home. The shared libraries use no WebView, no OkHttp cookie jar and no HTTP cache; image widgets are fetched without the session cookie. Unit test `QViewModelLogoutTest.operatorAToOperatorBLeavesNoResidue` covers both tiers.

### Provider end-session details

Register the installed package's exact callback separately as a provider **post-logout** redirect, even when it matches the existing login callback. The client sends `{"nativeLogout":{"postLogoutRedirectUri":"<registered callback>"}}` to the existing `POST /qqq/v1/logout`. Its optional `nativeLogoutData` contains `issuer`, `endSessionEndpoint`, `postLogoutRedirectUri` and sensitive `idTokenHint`. Old sessions or unsupported servers may legitimately omit this data. The ordinary logout request remains unchanged.

**Ordering (fix prepared 2026-11-05, not released):** for company sign-out the client sends the provider logout request *before* running the host's `beforeLogout` hook, then clears local state, then opens the browser. The scanner host's hook ends the device session (`POST /qbit/mobile-scanners/sessions/current/end`), which on the server runs the core logout and removes the QQQ session; running it first left no session for `POST /qqq/v1/logout` to describe, so `nativeLogoutData` was never returned and the browser never opened (observed on an MC9400 against a real Authentik fixture). The device-session end may now answer 401 because the login already ended; the client tolerates that and still clears local authentication. Ordinary sign-out is unchanged: host hook first, then the core logout.

The client clears QQQ session/private process state before opening AppAuth's end-session browser. It independently fetches discovery from the original login binding and checks the issuer, HTTPS end-session endpoint (without user information, query or fragment), and exact callback. A distinct in-memory, single-use state attempt binds completion to server, provider and endpoint. Login cannot start during company logout; cancellation, wrong state, reset or a late callback cannot restore a QQQ session. Browser cancellation, a failed server step or an end-session endpoint that fails these checks explicitly reports incomplete company sign-out. Returning from the provider is protocol completion, not an independent claim about every upstream SSO session.

The hint is deliberately held in transient ordinary classes with no generated value `toString`, never application preferences, ViewModel state, diagnostics, process values or application saved state. Parsing failures and HTTP diagnostics do not expose response bodies. AppAuth0.11.1 necessarily serializes its end-session request into Android Intents/saved Activity state, and the browser receives the hint in a URL query. This is not a zero-persistence guarantee. Do not enable URI/body logging, browser traces or proxy access logs containing query strings. AppAuth's warning on a state mismatch can contain state values; do not treat SDK debug output as a safe diagnostics feed. Native synthetic tests include a hint logcat/preferences canary; real-provider and hardware qualification are separate gates.

The real Authentik2026.8.5 desktop test established A's principal and QQQ logout invalidation, but a subsequent `prompt=login` request silently reused A's retained provider SSO. That failed freshness assertion remains valid evidence; the optional RP logout flow must pass its own actual A → company sign-out → fresh B acceptance before shared-handheld deployment. It does not patch provider internals or clear browser cookies in a test.

## Host storage and transport

Applications embedding the shared libraries must keep reusable session storage under
Android's `noBackupFilesDir` and exclude it from both cloud backup and device transfer.
Ordinary preference storage can carry session authority to a restored installation.
The operator session and display name are stored only as AES-256-GCM ciphertext (B-5) under a
non-exportable Android Keystore key (`qqq-mobile-operator-session`), bound to their preference
name; plaintext values from earlier versions are migrated on first read and removed, and an
unreadable value fails closed (sign in again). Sign-out removes session and name in one
DataStore transaction. The scanner's device enrollment stays in its own encrypted file under
its own Keystore key and is never touched by operator sign-out.
The scanner and sample hosts disable backup and define explicit transfer exclusions.
The sample now uses a no-backup store; it deliberately does not migrate its previous
backup-eligible settings, so an upgraded sample requires a fresh login.

The sample permits HTTP development environments and cleartext traffic only in debug
builds. Its release manifest rejects cleartext even for an old restored HTTP address.
Embedding applications must enforce the same release transport policy before allowing
authentication. The scanner's existing release HTTPS requirement remains in force.

## Verification status

The latest security qualification passes 109 JVM tests, scanner lint and APK assembly. All 32 selected native navigation/input/account/authentication/storage cases pass on TC22, including seven synthetic AppAuth request/result scenarios and ten additional authentication lifecycle regressions. See [the scoped security evidence](SECURITY-REVIEW-2026-10-31.md) and [native OAuth evidence](NATIVE-AUTH-ACCEPTANCE.md) for their boundaries. Earlier generated AppAuth notices were verified in debug/E2E APKs. A real configured Authentik sign-in remains a separate acceptance gate: it requires a reachable HTTPS QQQ server advertising the descriptor, an explicitly registered callback and an authorized test account. No live provider configuration was changed as part of implementation.

Primary references: [AppAuth Android 0.11.1](https://github.com/openid/AppAuth-Android/tree/0.11.1) documents external-browser authorization, PKCE and server-side exchange when a confidential secret is needed. [Authentik OAuth2 provider documentation](https://docs.goauthentik.io/add-secure-apps/providers/oauth2/) documents PKCE, exact redirect registration and global issuer mode.

Authentik's [version 2026.8.3 authorization implementation](https://github.com/goauthentik/authentik/blob/version/2026.8.3/authentik/providers/oauth2/views/authorize.py#L550-L560) handles `prompt=login` by requiring a new login event. Its [current ForceAuthn documentation](https://docs.goauthentik.io/add-secure-apps/providers/saml/#forceauthn) describes the analogous authentication-flow behavior. Actual configured-provider acceptance remains required.
