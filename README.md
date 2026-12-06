# magic-dns-rewrite

An example Android app for the **connect API (levels 2, 3 and 4) of [Magic V2Ray](https://github.com/vincentng295/Magic_V2Ray)**.

It asks Magic V2Ray for a temporary session that

- keeps using **the node Magic V2Ray is connected to right now**, or **`freedom://localhost`** (the built-in "no proxy"
  node) when nothing is connected, and
- turns **Hijack DNS on** and sets the **Proxy DNS to `https://9.9.9.9/dns-query`** (Quad9 over HTTPS).

Level 3 adds a second flow, **Magic AdBlock** (see [API level 3: Magic AdBlock](#api-level-3-magic-adblock)), and level 4 a
third one, **Magic Work Route** (see [API level 4: Magic Work Route](#api-level-4-magic-work-route)).

There is **no local proxy any more**: the old version ran a SOCKS5 server and rewrote port 53 to 9.9.9.9. Now Xray's own
DNS module does that job, and the app only talks to Magic V2Ray (it needs no permission and no network of its own).

```
 this app ── CONNECT(uri = nodeid://<id> | freedom://localhost, overrides) ──► Magic V2Ray
 this app ◄── getActiveNode / info / STATE_CHANGED ─────────────────────────── Magic V2Ray
```

It is deliberately small, so you can copy the parts you need: [`MagicV2Ray.java`](app/src/main/java/com/example/magicv2raydeeplink/MagicV2Ray.java)
is the whole client side of the API, [`NodePicker.java`](app/src/main/java/com/example/magicv2raydeeplink/NodePicker.java)
is the "which node?" decision (plain Java, unit-tested on the host).

## Why use the Magic V2Ray API instead of your own `VpnService` + xray-core config?

The obvious alternative is to build the VPN yourself: extend `VpnService`, bundle xray-core, generate a `config.json`,
bridge the TUN file descriptor to the core (tun2socks or Xray's own tun inbound), and ship all of it in your APK.
For an app whose real goal is "change a few network settings for a while" (here: DNS over HTTPS, or an ad-block
list), that is a lot of machinery. Delegating to Magic V2Ray removes it:

**1. Far less code and far less to maintain.**
This whole example has no `VpnService`, no native library, no config generator and no network code. The client is
one file ([`MagicV2Ray.java`](app/src/main/java/com/example/magicv2raydeeplink/MagicV2Ray.java)) and the "config" is
one line of JSON ([`DnsOverrides.java`](app/src/main/java/com/example/magicv2raydeeplink/DnsOverrides.java)).
Xray's config format changes between releases, and so do Android's VPN rules; with the API, Magic V2Ray follows
those changes, not your app.

**2. No VPN permission, no dangerous permissions, a smaller APK.**
The manifest declares no permission at all, only `<queries>` for package visibility. The app never owns the VPN slot,
never shows the system "VPN connection request" dialog, needs no foreground service or persistent notification of
its own, and does not bundle xray-core binaries for every ABI. It also has no network access, so there is nothing
for the user to audit on that side.

**3. It cooperates with the user's VPN instead of fighting it.**
Android allows one active VPN at a time. A self-made `VpnService` would kick out the user's existing VPN (or be
kicked out by it). With the API the user's setup stays the single VPN, and the app asks for a *temporary change* on
top of it: "keep the node I am using now, but use DoH DNS" or "add this block list". Your routing rules, hosts and
exclude list stay in force, and disconnecting brings the previous node and settings back. Re-implementing that
"layer on top of whatever is running" behaviour yourself would mean owning the user's node list and settings too.

**4. It reuses the user's node without ever seeing their credentials.**
Through `getActiveNode` and `nodeid://<id>` the app can say "use the node that is connected right now" without
learning its server address, UUID or password (the default *anonymous* level only reveals an opaque id, and the user
must grant access first). A standalone app would have to ask the user to paste or import their server links and
then store those secrets, which is a bigger privacy and security burden for both sides.

**5. The user stays in control, and the change is temporary.**
Every request is confirmed in Magic V2Ray (who asks, which node, what changes), and the user may choose
*Always allow* per app, bound to the app's signing certificate. Overrides are applied to a copy of the settings,
never saved, deleted on disconnect, and never survive a reboot. Only whitelisted keys of the right type are accepted
(`ExternalSession.sanitizeOverrides`); things such as `exposeSocks*` or routing to the user's saved nodes are
refused. Your app cannot silently reconfigure the device, which makes it easier for users to trust.

**6. Safer by construction than a self-made config.**
Hand-writing xray-core JSON invites mistakes that silently break connectivity or leak traffic (wrong DNS routing,
loops, missing `bypass`/`exclude` for the app itself, IPv6 leaks). The API accepts a small set of validated options
and Magic V2Ray generates and checks the real config, refusing the session if the result is invalid. The old
version of this example had to run a local SOCKS5 server and rewrite port 53 to 9.9.9.9; the traffic-loop risk that
came with it (hence the old `exclude` parameter) is gone, because Xray's own DNS module does the job.

**7. Capabilities that are hard to rebuild.**
Level 3 gives you things a small app would find costly to implement alone: block lists of tens of thousands of
domains passed as a file (`overridesUri`, up to 64 MB) with Xray's routing doing the matching, custom `geoip.dat` /
`geosite.dat` for the session, per-app routing with `process`, `sourceIP` / `sourcePort` rules and balanced
`policygroup://` nodes. Level 4 adds **custom outbounds** (extra nodes defined by the request, used by its own routing
rules, never mixed with the user's nodes) and the DNS servers that resolve their addresses. Root and non-root modes, the Quick Settings tile, the notification and the state events
(`STATE_CHANGED`) come with Magic V2Ray too.

**8. A faster path to a working feature.**
The flow is: check `info`, pick a node, send one `CONNECT` intent. You can prototype in an afternoon and spend your
time on what makes your app different, rather than on VPN plumbing, battery behaviour, reconnect logic and
per-device quirks.

### When you should still build your own

The API is not the right tool in every case. Prefer your own `VpnService` + xray-core when:

- you need a **different core, a custom protocol or a fully hand-written `config.json`** (Magic V2Ray's
  *Professional mode* owns that, and refuses sessions with overrides);
- you need **a setting that is not whitelisted**, or full control over the TUN device, MTU strategy and lifecycle;
- your product must **work on its own**, without asking the user to install another app (the API requires Magic V2Ray
  to be installed, at a level that supports what you use: check `Info.apiLevel` and the features);
- you need to **run unattended** with no confirmation: every session is confirmed unless the user picks *Always
  allow*, and deep links are never trustable;
- you want your **own branding, UX and update channel** for the whole VPN experience.

In short: if your app *customises* a VPN session, use the API; if your app *is* the VPN, build your own.

## How it works

1. **Which node?** (API level 2) The app calls `getActiveNode`:
   - Magic V2Ray is connected through a node (the user's own pick, or one that another app set) and its uri is usable
     (`nodeid://<id>` at the default *anonymous* level) → that node is requested again, so traffic keeps using it;
   - not connected, the built-in no-proxy node, or a node the app may not see → `freedom://localhost`.
2. **Permission.** Reading nodes needs the user's OK. On the first connect `getActiveNode` answers
   `permission_required`; the app then starts `REQUEST_NODE_ACCESS` with `startActivityForResult` and asks again. The app
   asks for the *anonymous* level only: `nodeid://<id>` is enough to connect, no server or credentials are revealed.
   If the user refuses (or Magic V2Ray is older than level 2) the public state decides: connected through the user's own
   node → no `uri` is sent and the selected node is kept; anything else → `freedom://localhost`.
3. **Connect.** One request carries `uri`, `name` and `overrides`. Magic V2Ray shows a confirmation (who asks, the node,
   what changes). After you accept, the session lasts until it is disconnected; your own nodes and settings are never
   changed, and disconnecting brings your previous node and settings back.
4. **Overrides.** Magic V2Ray applies them to a *copy* of your settings for the length of the session. They are never saved.

### The overrides it sends

```json
{ "traffic": { "hijackDns": true, "foreignDns": "https://9.9.9.9/dns-query" } }
```

- **`traffic.hijackDns = true`**: the device's DNS queries are answered by Xray's DNS module.
- **`traffic.foreignDns`**: the *Proxy DNS* upstream (comma separated list, replaced for the session). Whether it is
  reached through the node or directly follows your *DNS via proxy* setting, which the app leaves alone.
- Nothing else is overridden: your routing rules, hosts, exclude list and other settings stay in force. (No `exclude`
  request parameter either: there is no local server whose traffic could loop back into the VPN.)
- Only whitelisted keys are accepted (`ExternalSession.sanitizeOverrides` in Magic V2Ray). The text lives in
  [`DnsOverrides.java`](app/src/main/java/com/example/magicv2raydeeplink/DnsOverrides.java).
- Intent: the extra `overrides` is the JSON text. Deep link: `overrides=<base64url of the JSON, no padding>`.

See full details of the API in [overrides_api.md](./overrides_api.md).

### Two ways to call Magic V2Ray

| Button | Call | Notes |
|---|---|---|
| Connect (intent) | `startActivity` with action `com.huskydg.magicv2ray.action.CONNECT` and extras `uri`, `name`, `overrides` | Android tells Magic V2Ray which app called it, so `nodeid://` works. A request with overrides is confirmed, unless the user set this app to *Always allow* (then changed overrides are not asked again) |
| Connect (deep link) | `magicv2ray://connect?uri=<urlencoded>&name=<name>&overrides=<base64url>` | Works for websites too, but is always confirmed and refuses `nodeid://`: the app then sends no `uri` and the selected node is kept |

Disconnecting is `com.huskydg.magicv2ray.action.DISCONNECT` or `magicv2ray://disconnect`.

## API level 3: Magic AdBlock

The third button sends a **block list** as one routing rule, in a **file**, for the length of the session:

```json
{ "routing": { "mode": "prepend", "rules": [ { "domain": ["domain:doubleclick.net", "domain:adnxs.com", "..."],
                                                "outboundTag": "block", "remarks": "Magic AdBlock" } ] } }
```

What it shows of level 3:

- **No limit on rules, `domain` as an array.** A real block list has tens of thousands of domains; 60,000 of them are
  about 2 MB of JSON (checked by `tests/BlockListOverridesTest.java`), far over the 256 KB of the `overrides` text.
- **`overridesUri`.** The JSON is written to `cache/overrides/adblock.json` and shared as a `content://` URI through a
  `FileProvider` (`res/xml/file_paths.xml`, the `<provider>` in the manifest). `MagicV2Ray.connectWithFiles` puts that
  URI in the intent's `ClipData` with `FLAG_GRANT_READ_URI_PERMISSION`; without the grant Magic V2Ray refuses it. The file
  replaces the `overrides` extra, so this request carries no DNS overrides.
- **Intent only.** A deep link or a shell cannot grant a URI, so the button has no link variant.
- **Level check.** The app tests `Info.supportsOverridesFile()` (`api.level >= 3` and feature `overrides_uri`) first: an
  older Magic V2Ray would ignore the extra and connect with no block list at all.
- The node is chosen exactly as for the DNS button (the node in use, else `freedom://localhost`).

The list is `app/src/main/assets/blocklist.txt` (hosts file lines, plain domains or `||domain^`; a small sample). Put a real
list there, e.g. a hosts file from [StevenBlack/hosts](https://github.com/StevenBlack/hosts), and rebuild.

Other level 3 parts that `MagicV2Ray.java` already supports on the client side: custom `.dat` files (`Asset`, `assets`
extra) and the `Info.limit(...)` readout. `policygroup://`, `process`, `sourceIP` and `sourcePort` are described in
[overrides_api.md](./overrides_api.md#7-api-level-3-apps-only).

## API level 4: Magic Work Route

The fourth button keeps the node in use for everything, and sends a few domains through **another server that the request
itself defines**: a *custom outbound*. You type its node link in the text field above the button.

```json
{ "traffic": { "dnsOutboundDomain": "localdns, https://one.one.one.one/dns-query, 1.1.1.1" },
  "routing": { "mode": "prepend",
               "outbounds": [ { "name": "work", "uri": "vless://...@work.example.com:443?...#Work" } ],
               "rules":     [ { "domain": ["geosite:google", "domain:github.com"], "outboundTag": "work",
                                "remarks": "Magic Work Route" } ] } }
```

What it shows of level 4:

- **`routing.outbounds`.** `{name, uri}` entries (up to 64) that exist only for this request's rules. A rule reaches one by
  its `name` as `outboundTag`, next to `proxy`, `direct` and `block`. `name` is 1 to 32 characters of `A-Za-z0-9_.-`
  (`proxy`, `direct`, `block` are reserved, any case); `uri` is a node link, `freedom://localhost` or a `chain://` of node
  links, **never** `nodeid://` (also not as a hop) and never `policygroup://`.
- **Not the node of the connection.** The node chosen by `NodePicker` (the one in use, else `freedom://localhost`) stays
  `proxy`; the custom outbound is only an extra target. It is independent of the user's nodes: never saved, never listed in
  Magic V2Ray, and gone when the session ends. A rule that targets a name nobody defined is dropped.
- **`traffic.dnsOutboundDomain`.** The DNS servers used *only* to resolve the address an outbound dials (the custom
  outbound's own domain here), never an app's queries. `localdns` means the device's own resolvers.
- **Level check.** The app tests `Info.supportsCustomOutbounds()` (`api.level >= 4` and feature `custom_outbounds`) first:
  an older Magic V2Ray drops `routing.outbounds` **silently**, and with it the rule, so it would connect with none of this
  routing. `Info.level4()` shows `api.customOutbounds.max` in the status line.
- **Validation on the client too.** [`CustomOutboundOverrides`](app/src/main/java/com/example/magicv2raydeeplink/CustomOutboundOverrides.java)
  checks the name and the uri with the same rules as Magic V2Ray before it sends anything (and escapes the uri in the
  JSON), so a request is not half-dropped on the other side. It is plain Java, tested on the host.
- **The server is a secret.** The app logs only the scheme (`vless://...`), the confirmation dialog in Magic V2Ray shows the
  plaintext warning for each custom outbound, and the request goes by **intent only**: do not put a node link in a deep link.
- The JSON is small, so it travels as the `overrides` extra. A real setup with many outbounds or rules can use
  `overridesUri` (level 3) exactly like the AdBlock button: `outbounds` is just another key of the same JSON.

To change what is routed, edit `CustomOutboundOverrides.DOMAINS` (Xray matcher syntax: `geosite:...`, `domain:...`, ...);
rules can also use `process` (packages), `ip`, `sourceIP` and `sourcePort`, see [overrides_api.md](./overrides_api.md#8-api-level-4).

## Knowing when Magic V2Ray disconnects

Magic V2Ray can end the session without this app doing anything (the user taps Disconnect there or in the Quick Settings
tile, the engine crashes, ...). While the screen is open the app listens (`MagicV2Ray.listen()`) for the broadcast
`com.huskydg.magicv2ray.event.STATE_CHANGED`, logs it and refreshes the info line. `MagicV2Ray.info()` asks the read-only
provider `content://com.huskydg.magicv2ray.api` (`getInfo`) for the version, the API level, the features and the state.

Calls to the provider (`info`, `state`, `activeNode`) must not run on the main thread, the events can arrive twice
(`listen()` drops the copy), and the manifest needs `<queries><package android:name="com.huskydg.magicv2ray"/></queries>`
(already there). If Magic V2Ray itself is killed in non-root mode nothing can be sent: call `MagicV2Ray.state()` when that
matters. The full description of every call, extra and rule is the comment at the top of
[`MagicV2Ray.java`](app/src/main/java/com/example/magicv2raydeeplink/MagicV2Ray.java), written so that another developer,
or an AI assistant, can reuse the client in a different app.

## Usage

1. Install a Magic V2Ray with API level 2 (`api.features` has `nodes` and `connect_freedom`; level 3 with `overrides_uri` for the block list; level 4 with `custom_outbounds` for the work route) and this app.
2. Open this app and tap **Connect (intent)**. The first time, allow it to read your nodes in Magic V2Ray.
3. Confirm the session in Magic V2Ray. The log shows the choice, e.g. `active node: selected "My server" -> nodeid://k3x...`
   or `active node: not connected -> freedom://localhost`.
4. For the block list, tap **Connect + block list (API 3, file)** instead. The log shows how many domains were read and the size of the file.
5. For the work route, paste a node link (`vless://`, `trojan://`, `ss://`, `chain://` ...) in the text field and tap **Connect + custom outbound (API 4)**. The log shows the scheme of the outbound and the domains routed to it, never the server.
6. Tap **Disconnect** when you are done, or disconnect inside Magic V2Ray.

### Things to know

- **Level 3 for the block list.** Magic V2Ray older than level 3 has no `overrides_uri`: the button logs that and sends nothing.
- **Level 4 for the work route.** Magic V2Ray older than level 4 has no `custom_outbounds`: the button logs that and sends nothing (an older one would drop the outbound and the rule without a word).
- **Level 2 for the node choice.** An older Magic V2Ray (level 0 or 1) cannot say which node is in use: the app falls back
  as described above. One without `overrides` ignores the extra and connects with its own settings.
- **`freedom://localhost`** is Xray as a pure router: nothing goes through a proxy, your routing rules still apply, and the
  DoH queries to 9.9.9.9 leave the device directly.
- **A node set by another app's session** is only reused when its uri is visible to the app (it is one of the user's
  own nodes, or access was granted at the full level); a hidden one falls back to `freedom://localhost`.
- **Professional mode** in Magic V2Ray owns the hand-written config, so it refuses a session with overrides.
- **Android 11+ package visibility.** The manifest declares `<queries>` for Magic V2Ray; without it `startActivity` cannot see the app.

## Build

```sh
./build.sh --test    # host tests (node choice, overrides JSON, custom outbounds): needs a JDK only
./build.sh           # tests + release APK in dist/ (needs the Android SDK and Gradle 8.7+, or ./gradlew)
./build.sh --debug   # debug APK
```

The project has no Gradle wrapper; open it in Android Studio, or run `gradle wrapper` once to create one.

The project now depends on `androidx.core` (only for `FileProvider`), so `gradle.properties` has `android.useAndroidX=true`.

**Signing.** Set `EX_KEYSTORE`, `EX_KEYSTORE_PASSWORD`, `EX_KEY_ALIAS` and `EX_KEY_PASSWORD` to sign with your own key;
otherwise the debug key is used so the APK still installs.

**CI** (`.github/workflows/ci.yml`): shellcheck → host tests → build APK → upload artifact. Pushing a tag `v*` publishes a
release. Optional secrets: `EX_KEYSTORE_BASE64`, `EX_KEYSTORE_PASSWORD`, `EX_KEY_ALIAS`, `EX_KEY_PASSWORD`; without them
the APK is signed with the debug key.

## Layout

| File | What it does |
|---|---|
| `MagicV2Ray.java` | The whole client of the API (levels 2 to 4): connect (`uri` optional, `overrides`) / disconnect, info, state, active node + node access request, state-event listener; documented for reuse |
| `NodePicker.java` | The node choice: the connected node, else `freedom://localhost`; the fallback without permission; no Android dependency |
| `CustomOutboundOverrides.java` | The level 4 `overrides` JSON: one custom outbound (`routing.outbounds`), a rule that targets it by name and `traffic.dnsOutboundDomain`; validates the name and uri like Magic V2Ray; no Android dependency |
| `BlockListOverrides.java` | The level 3 `overrides` JSON: a block list as one prepended `block` rule, parser for hosts / plain / `||domain^` lines, streamed to a `Writer`; no Android dependency |
| `DnsOverrides.java` | The `overrides` JSON: Hijack DNS on, Proxy DNS `https://9.9.9.9/dns-query`; no Android dependency |
| `MainActivity.java` | Shows Magic V2Ray's info, resolves the node (asking for permission once), calls Magic V2Ray with the overrides, logs state events |
| `tests/NodePickerTest.java` | Host-side tests of the node choice, run by `./build.sh --test` and by CI |
| `tests/BlockListOverridesTest.java` | Host-side tests of the line parser, the exact JSON, and that 60,000 domains need the file |
| `tests/CustomOutboundOverridesTest.java` | Host-side tests of the name / uri rules (reserved names, `nodeid://`, `policygroup://`, length), the exact JSON and its escaping |
| `tests/DnsOverridesTest.java` | Host-side check of the overrides JSON (balanced, exact keys, nothing else) |

## License

Released into the public domain as an example: copy whatever you need.