# Delta VPN 1.3.0 — Android preview

نسخه اولیه اختصاصی دلتا. رابط فارسی، وارد کردن یک لینک ساب، دریافت کانفیگ‌های استاندارد VLESS/VMess/Trojan/SS، انتخاب سرور، اتصال و قطع اتصال از طریق Android VpnService و Xray.

- Only HTTPS on the exact allowed host and port, with /sub/token path. No redirects, arbitrary config input or nested subscription imports.
- No customer subscription token is committed; the user's real link has not been accessed.
- One subscription at a time; manual refresh while disconnected. Text/Base64 lists, Xray JSON and WireGuard config from the approved subscription origin. Other response formats, automatic refresh, account login, bot integration, and server-side ownership proof are deferred.
- The client allowlist is a product restriction, not a tamper-proof server-side authentication mechanism. Local Android private storage is not encrypted against root; do not use real credentials in logs. No telemetry in Delta overlay.
- UI uses pinned upstream v2rayNG 2.3.15 (commit 57907cf354d9769200ed4717b4430d605abe0952). Source overlay under delta/, reproducible preparation in scripts/prepare.py. GPL-3.0 upstream license applies to derivative distribution; preserve upstream license, notices and corresponding source. See https://github.com/2dust/v2rayNG and https://github.com/2dust/AndroidLibXrayLite.
- Package com.delta.vpn. Debug build for testing only; use a stable privately held release signing key before distributing. A CI debug key can change between runs; test installs may require uninstalling old builds.
- APK build: GitHub Releases → DeltaVPN-1.3.0-arm64.apk (source archive separate). Not a release until compiled and device-tested.
- Future architecture: replace DeltaSubscriptions with authenticated backend; add login/refresh token flow without changing upstream VPN lifecycle. Keep admin credentials on server only.

## Acceptance tests (device)
1. Reject external hosts, HTTP, single configs, redirects and malformed links.
2. Import a valid Delta sub; compare available nodes against v2rayNG.
3. Grant VPN permission; select node, connect, verify an HTTPS request and public IP, disconnect.
4. Reject permission; verify no active connection shown.
5. Reopen while connected, check UI state. Refresh with invalid link, verify existing subscription remains usable.
6. Test Wi-Fi/mobile data and airplane-mode recovery. Validate DNS/IPv6 behavior. Do not claim kill switch or fail-closed behavior until verified.

## 1.0.1
Use upstream share-link and Xray custom JSON parsers for trusted panel responses, including Base64 variants. HTML and unsupported JSON have distinct errors. Do not log or commit real subscription tokens. ARM64 APK is published separately in Releases.

## 1.1.0
Two separate screens matching the Delta reference: logo and paste/import on onboarding, dashboard with real subscription quota from Subscription-Userinfo, remaining days, circular VPN control, selected server and upstream real-delay testing. Unknown data displays a dash or an unavailable message. Manual refresh while disconnected updates account data. Buy/login integration is deferred; no unknown purchase URL is invented. Device visual and connection acceptance tests still required.

## 1.1.1
Delta brand symbol replaces the placeholder launcher and onboarding icon. The VPN power control uses a vector drawable rather than a font glyph. No VPN or subscription logic changes.

## 1.2.0 owner-only account preview
Username/password login replaces direct subscription import. The confirmed production API URL is `https://bot.deltajanebishop.ir/deltabotvps/delta_app_api.php`. GitHub Actions repository variable `DELTA_APP_API_URL` can override it for a separate trusted deployment. The endpoint is public configuration, not a secret. Accounts and stock are managed on deltashopsiavash/deltabotvps (repository `deltabotvps`). Session lives in memory only; login again after restarting the app. Connect and refresh recheck session and upstream quota/expiry. Each upstream subscription must be provisioned independently with its real quota and expiry. No public purchase, server-side provisioning, running-session revocation, or production signing yet. Do not distribute before device and backend tests.

## 1.3.0 shared catalog preview
The mother bot fetches and extracts manually entered subscription URLs; every active account receives the same deduplicated share-link catalog. Account login and expiry remain server-checked. Plan GB is nominal only; real per-account traffic quota and revocation of already-issued shared credentials cannot be enforced without distinct upstream identities or a metering gateway. Raw source URLs are not sent to the app. Refresh after catalog changes while disconnected. No public sales. This requires the updated backend; old single-sub API clients are incompatible. Existing private stock is not automatically shared.

## 1.3.1
Shared catalog accepts complete Xray JSON profiles and raw WireGuard configurations as well as share links. Mixed formats append to a single catalog, using the pinned upstream parsers. Backend 1.3.1 reports safe extraction errors; no raw source response or credentials are displayed. Test on a real device before public release.

## 1.3.2
Login controls no longer wait indefinitely for a stopped VPN daemon. Ordered registration acknowledges a running daemon, and a missing receiver resolves to disconnected. Inputs can be edited while initializing; login checks service state before importing. Verify cold launch and login on device. The backend plan picker generates demo credentials automatically.

## 1.3.3
Android Keystore encrypted session token; automatic authenticated restoration, no saved password. New tokens are valid through account expiry and revoked by owner reset/deletion. Server UTC timestamp anchors the local monotonic countdown; VPN service receives the deadline and stops at expiry when scheduled, including with UI closed. This is client-side expiry enforcement, not upstream credential revocation. Purchased volume only; consumed/remaining bytes unknown with shared credentials. Device and background lifecycle tests required.

## 1.4.0 dedicated PasarGuard preview
Requires dedicated backend provisioning. Each account receives only its own configurations and verified panel data_limit / used_traffic / expire. Displays real remaining bytes and time, polls panel usage via backend every 60 seconds while the UI is alive and connected, and refuses connection if panel quota/status disallows it. Panel/node enforcement remains authoritative, polling is not instant. Session restoration remains encrypted. Old shared accounts are not migrated automatically. Device and real node quota tests required; no public sales yet.

## 1.4.1
Startup shows a dedicated branded loading screen instead of flashing the credential form during encrypted session restoration. Both the loading and sign-in logo are circular, with the existing artwork preserved. Removed the separate reset-session button from login; normal sign-in and dashboard sign-out remain available. Transient failures return to the existing sign-in screen and permit a retry via the normal login button. Dashboard design, backend, and quota logic unchanged. Verify cold start and offline retry on device.

## 1.5.0
Animated aurora background, localized Persian/English custom UI and remembered language, animated sign-in spinner, server selector and real-latency quick connect after entitlement refresh, compact account drawer, purchase/support links from server public_config. Quick connect chooses the lowest successful measured latency (not a bandwidth guarantee). Contacts require updated backend and owner configuration. System VPN dialogs and remote node names remain controlled by OS/provider. Existing quota and encrypted session handling preserved. Device test needed.

## 1.5.1
Server-configured subscription refresh (default five minutes), versioned global commands; status checks about every 30 seconds while UI or VPN daemon is active. Daemon stages new catalog without altering selected running config for quiet refresh; changed configs take effect at next connection. Forced mode reloads core using current VPN interface and may briefly interrupt traffic. Offline/force-stopped devices receive latest data on next login/reconnect; Android scheduling/network may delay checks. Failed downloads are retried. Old APK cannot execute commands. Real daemon and device testing required.

## 1.5.2
Animated abstract network mesh, title and circular logo above power control, compact ping row, no technical protocol label, version prefix, separate stale usage warning in account card, and power pulse. License notices retained via separate dialog. No backend changes; API failure root cause not diagnosed by this UI change. Device testing required.

## 1.6.0 preview
Device-bound app sessions and device list/revocation. Device IDs identify installations, not tamper-proof physical hardware. Individual network usage is unavailable because panel credentials remain shared within an account. No independent network revocation. Live quota/expiry from backend. License materials retained in source; account-menu button removed. Requires updated backend and device testing.

## 1.6.1 preview
Dedicated full-screen device management instead of list dialog. Network-level individual usage remains unavailable.


## 1.7.6 — administrator-controlled updates
The account drawer retains subscription refresh and adds an APK download button only if the mother bot enables a newer official stable release. The button opens the exact public GitHub APK in the browser, with explicit Android installation confirmation. No background install. Update policy is disabled by default and checked on drawer open and approximately every 60 seconds while visible. Verify on device before public distribution: disabled/equal/older versions remain hidden; a newer enabled version displays; disabling hides it; offline API failure hides it. Existing 1.7.5 installations must first install 1.7.6 manually. Keep the permanent signing certificate and package ID. The signed private prerelease is not the public stable release.

## 1.7.7 — cleaner account drawer
Remove the manual subscription refresh button and the visible last-received counter and delayed-update message in both languages. Keep automatic polling, quota/expiry enforcement, and the remotely controlled official app update button. Last-known quota is muted if a status poll fails; no delay label is shown. No backend change required. Device testing remains required.

## 1.7.8 — preserve sessions across panel edits
Transient catalog/API/import failures no longer delete the signed-in account or last usable catalog. The API can return authenticated quota separately from unavailable configs (new client opt-in). The app retries while disconnected, retries stored-session restoration, and validates a fresh catalog before starting a tunnel. Explicit authenticated session revocation still removes access; expired or exhausted subscriptions still cannot connect. Existing quiet/forced refresh policy remains. Verify on physical device by changing a panel node while connected/disconnected, injecting temporary API errors, recovering, and explicitly revoking a test session.

## 1.7.9 — responsive connection controls
Background subscription polling no longer takes the foreground busy flag. Explicit connection/disconnection, ping tests and sign-out cancel the pending UI poll; cancelled or stale responses cannot update the current UI. Catalog imports and local clear operations are serialized. A new connection still validates a current subscription and imports its catalog first. The power button keeps full opacity during a user-requested operation, with existing status messages. Device acceptance: throttle the status API, tap connect and disconnect during polling, verify prompt feedback, no duplicated requests to start the service, no stale session restoration and no bypass of entitlement checks.

## 1.8.0 — Delta notifications, real ping and lighter sampling
Replace legacy V notification icons with a monochrome Delta mark; Android's VPN indicator and required foreground notification remain. Disconnected real ping removes the premature 1-second TCP gate, retries the existing alternate HTTPS test endpoint, and reports failed probes. While connected, ping measures the active tunnel without an extra IP lookup. Move periodic native statistics reads off the daemon main looper; notification updates remain on the main looper. No artificial throughput cap or forced periodic reconnection is introduced. Long-session throughput still requires a controlled device/server test; moving stats is a responsiveness improvement, not proof of the slowdown root cause.

## 1.8.1 — neon connected power button and session clock
Custom hardware-accelerated Canvas power control with glassy blue depth, cyan orbiting arcs and expanding rings when connected, static when disconnected. Animation respects system reduced-motion settings and pauses off-screen. The VPN daemon reports monotonic time of actual successful connection in state broadcasts; the timer survives Activity recreation and screen-off, hides and resets when the tunnel stops, and remains continuous on in-place core reload. Device acceptance: connect, background/reopen, rotate or change language, disconnect/reconnect, check 00:00:00 starts anew; check compact screens and animation disabled. No API or server changes.


## 1.8.5 — Android system kill switch and recovery
Open Security settings → Android VPN settings → Delta VPN gear → Always-on VPN + Block connections without VPN. Lockdown is enforced by Android, not by a UI preference. Both are off until the user enables them. Android 10+ provides service-side lockdown state; unsupported OEM settings reads are shown as unknown. Manual stop pauses Delta recovery; system blocking stays in force until manually disabled in Android settings. System-started service validates the saved encrypted session and imports fresh profiles before starting. Optional recovery probes use the running core after successful entitlement validation, with consecutive failures and repair cooldown. Foreground unexpected-stop retries are bounded; background process recovery depends on Android Always-on. No bypass of quota, expiry or revoked sessions. Test on real devices: Wi-Fi/mobile handover, server blackhole, force-stop, reboot/unlock, manual cancel/disconnect, expired/revoked account, IPv4/IPv6/DNS leak tests, and disabling lockdown to regain normal internet. App's control-plane/tunnel sockets are necessarily exempt; lockdown does not remove intentional direct routing inside a provider configuration.


1.8.6 hardens the security settings entry points on startup/login, distinguishes last-reported state from readable system lockdown state, handles missing saved sessions, and adds structural CI checks. These checks are not a substitute for Android traffic-leak tests.


## 1.9.1 — real ping batch completion
Test distinct profiles in a first pass before retrying failed probes against an independent Cloudflare HTTPS endpoint. Cap concurrent native probes to four; keep upstream serialization of full custom Xray configs to avoid native teardown crashes. Track completed profiles, distinguish pending, no reply and incomplete states, and use a 90-second inactivity watchdog instead of a fixed two-minute whole-batch cutoff. Keep real tunnel measurements, no fabricated TCP-only values. While connected the existing single active-tunnel test remains unchanged. Verify with a physical Android device and the actual eight-node catalog on mobile data and Wi-Fi, including unreachable nodes, repeated tests, and quick connect. A test failure is not proof that the corresponding server is offline.


## 1.9.2 — connected server latency
Preserve previous ping results through ordinary account validation and connect. A memory-only digest of the complete connection identity and raw custom config carries over a successful result when a GUID changes but the underlying profile is exactly identical; changed profiles are not matched by name. Nonnegative rounded native latency (including 0 ms) is accepted. The daemon reports the actual running GUID and session timestamp. Automatically measure only that running core on connection and while the dashboard is foregrounded (60 seconds after success, 20 seconds after a failed test); manual connected ping uses the same path. Retain the last successful value with an explicit last-ping label if a new measurement fails. Other rows hide their cached values while connected, and disconnected mode shows the catalog results again. Disconnected tests retry failed profiles against distinct Google/Cloudflare/Apple HTTPS destinations in separate passes; "Test failed" is not a declaration that the server is offline. Native standalone probes can differ from actual tunnel operation, especially for custom routing. No direct TCP or invented latency fallback. Physical Android acceptance required before bot-controlled public distribution.


## 1.9.3 — active connection and temporary ping display
Catalog measurements expire 15 seconds after the test completes, or 15 seconds after connection starts; a disconnect clears all displayed measurements. The active server has a separate live sample refreshed 10 seconds after a successful measurement, or retried after 5 seconds on failure while the dashboard is foregrounded. A previous sample is explicitly labeled stale when verification fails. HEV sessions with default no-auth local SOCKS use actual HTTPS through the running local proxy (normal TLS validation, no redirect or direct fallback); native measurement remains for non-HEV/authenticated local SOCKS. Normalize a unique custom SOCKS inbound to the private local HEV endpoint, preserving its routing tag and remote outbounds. Standalone custom probes avoid a direct-first configuration with one unambiguous remote proxy. Debounce upstream handovers, ignore stale network callbacks, serialize reloads, do not misreport a transient in-place reload as disconnect, require three failed health probes before optional recovery. Entitlement, expiry, and revocation enforcement remain unchanged. Real device testing required; no guarantee of connectivity or all profiles responding to test destinations.
