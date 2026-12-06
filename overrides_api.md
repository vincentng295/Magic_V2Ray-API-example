# Magic V2Ray – Control API: `overrides`

Lets another app (or a web page) start a **temporary session**: connect to a node and/or change settings
for the duration of that session only. The user's saved nodes, settings, exclude list and hosts are never
modified. This file summarises the **Control API of Magic V2Ray up to API level 4**; the source of truth is
`docs/API.md` of the Magic V2Ray app (`ExternalSession.sanitizeOverrides`, `ExternalAssets`). Level 3 is described in
section 7, level 4 in section 8.

## 1. Ways to send a request

| Channel | Format |
|---|---|
| Deep link | `magicv2ray://connect?uri=<node uri>&name=<name>&exclude=<pkg,pkg>&overrides=<base64url JSON>` |
| Intent (activity) | action `com.huskydg.magicv2ray.action.CONNECT`, extras below |
| Broadcast | same action, handled by `ExternalControlReceiver` |
| Disconnect | `magicv2ray://disconnect` or action `com.huskydg.magicv2ray.action.DISCONNECT` |

| Param / extra | Type | Notes |
|---|---|---|
| `uri` | string | Node URI (`vless://`, `trojan://`, `ss://`, ...) or, from API level 2, `freedom://localhost`, `nodeid://<id>`, `chain://...` (see 1.1). Max 8192 chars. **Optional when `overrides` is given**: the node the user selected keeps being used. |
| `name` | string | Display name (status bar, notification, tile). Max 60 chars, control chars stripped. Display only, never trusted. |
| `exclude` | string (`a,b;c`) or `String[]` | Packages to keep out of the VPN **for this session** (e.g. the caller itself). Max 8, must look like a package name. Not the same as `overrides.exclude` (see 3.3). |
| `overrides` | JSON string (intent) / base64url JSON (deep link) | Setting overrides, described below. Max 256 KB decoded. |
| `overridesUri` | string (`content://`) | **API level 3, apps only.** The same JSON as `overrides`, in a file (max 64 MB). Replaces the `overrides` extra. Needs a URI grant: see 7.2. |
| `assets` | JSON array string | **API level 3, apps only.** Custom `.dat` databases `[{"name":"geosite.dat","uri":"content://..."}]`: see 7.3. |

A request with neither a valid `uri` nor valid `overrides` (or `overridesUri`) is rejected.

Deep link encoding: UTF-8 JSON → base64url, **no padding** (`URL_SAFE | NO_WRAP | NO_PADDING`).
In an intent extra you may pass the raw JSON (string starting with `{`) instead.

### 1.1 Special `uri` values and the node in use (API level 2, apps only)

| `uri` | Meaning |
|---|---|
| `freedom://localhost` | the built-in "no proxy" node: Xray as a pure router, every routing rule still applies |
| `nodeid://<id>` | one of the user's own nodes. Only for a verified app (explicit intent, never a link or broadcast) that the user allowed to read nodes (either level). |
| `chain://localhost/?hopList=<urlencode(JSON array of node uris)>` | a proxy chain of 2 to 16 hops; hops may be `nodeid://` too |
| `policygroup://localhost/?type=<strategy>&members=<urlencode(JSON array of node uris)>` | **API level 3.** A group defined by the request: Xray balances between 2 to 256 members. `type`: `random` (default), `roundRobin`, `leastPing`, `leastLoad`. See 7.4. |

Which node is in use right now (needs the user's permission, apps only):

```java
Uri api = Uri.parse("content://com.huskydg.magicv2ray.api");
Bundle b = getContentResolver().call(api, "getActiveNode", null, null);   // not on the main thread
// status: ok | permission_required | unknown_caller | unavailable
if ("permission_required".equals(b.getString("status"))) {
    // MUST be startActivityForResult (that is how the caller is verified); RESULT_OK = granted
    startActivityForResult(new Intent("com.huskydg.magicv2ray.action.REQUEST_NODE_ACCESS")
            .setPackage("com.huskydg.magicv2ray"), 42);
}
// json = {connected, known, source, session?, node:{id, name, protocol, uri}}
// source: "selected" (the user's pick) | "session" (an app set it) | "direct" (the no-proxy node)
// node.uri: nodeid://<id> at the anonymous level (default), the real link at the full level,
//           <scheme>://hidden for an app-set node an anonymous reader may not see
```

This example reuses the node in use by sending `node.uri` back as `uri`, and `freedom://localhost` when it is not
connected (see `NodePicker.java`).

## 2. Full example

```json
{
  "traffic": { "mux": true, "mtu": 1400, "directDns": "quic+local://223.5.5.5" },
  "network": { "networkMode": 1, "allowTether": false, "bypassIfaces": ["tailscale0"], "bypassVpnService": true },
  "exclude": { "apps": ["com.example.app"], "mode": "add", "enabled": true },
  "routing": { "domainStrategy": "IPIfNonMatch", "mode": "prepend",
               "rules": [ { "domain": "geosite:google", "outboundTag": "proxy", "remarks": "temp" } ] },
  "hosts":   { "mode": "merge", "entries": { "example.com": "1.2.3.4", "b.com": ["::1", "10.0.0.1"] } }
}
```

Meaning: enable mux and set MTU 1400; direct DNS over `quic+local://223.5.5.5`; network mode 1 with tethering
off; interface `tailscale0` bypasses Xray; VPN-service bypass on; add `com.example.app` to the user's exclude
list; put a temporary Google→proxy rule in front of the user's rules; add two host entries on top of the user's hosts.

Every section is optional. Unknown sections and keys are ignored.

### Sending it

```java
Intent i = new Intent("com.huskydg.magicv2ray.action.CONNECT")
        .setPackage("com.huskydg.magicv2ray")
        .putExtra("uri", "vless://...")
        .putExtra("name", "My VPN")
        .putExtra("exclude", new String[]{ getPackageName() })
        .putExtra("overrides", overridesJson);
startActivity(i);   // or sendBroadcast(i)
```

```js
const b64 = btoa(String.fromCharCode(...new TextEncoder().encode(JSON.stringify(ov))))
  .replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/, '');
location.href = 'magicv2ray://connect?uri=' + encodeURIComponent(uri) + '&overrides=' + b64;
```

## 3. Sections

**Validation rule for all sections:** only whitelisted keys of the exact type and range are applied.
A wrong type or out-of-range value is **dropped silently, never coerced** (e.g. `"mtu": "1400"` is ignored).
If the whole JSON is invalid / not decodable, all overrides are discarded.

### 3.1 `traffic` (same keys as the Traffic settings tab)

| Key | Type / allowed values |
|---|---|
| `loglevel` | `debug` \| `info` \| `warning` \| `error` \| `none` |
| `sniffing`, `routeOnly`, `dnsViaProxy`, `hijackDns`, `mux`, `fragment`, `localDns`, `fakeDnsLocal` | boolean |
| `queryStrategy` | `UseIP` \| `UseIPv4` \| `UseIPv6` \| `UseSystem` |
| `mux_connections` | integer 1–1024 |
| `mtu` | integer 576–9000 |
| `fragment_packets`, `fragment_length`, `fragment_interval` | string, max 32 |
| `pinnedPeerCertSha256` | string, max 512 |
| `foreignDns` | string, max 4000 (comma separated servers). The "Proxy DNS" list, e.g. `https://9.9.9.9/dns-query` |
| `directDns` | string, max 500 |
| `directDnsDomains` | string, max 8000 |
| `dnsDisableCache`, `dnsServeStale`, `dnsDisableFallback`, `dnsDisableFallbackIfMatch`, `dnsParallelQuery`, `dnsUseSystemHosts` | boolean |
| `dnsServeExpiredTTL` | integer 0–86400 |
| `dnsOutboundDomain` | **Level 4.** string, max 2000: the DNS servers that resolve the address an outbound dials (see 8.2). Comma or space separated, `localdns` = the device's resolvers |

### 3.2 `network` (same keys as the Network settings tab)

| Key | Type / allowed values |
|---|---|
| `networkMode` | integer 0–2 (same values as the Network mode setting) |
| `allowTether`, `enableIPv6`, `enableIPv6ULA`, `bypassVpnService` | boolean |
| `upstreamIface` | `auto` or an interface name (`[A-Za-z0-9_.:+-]`, 1–15 chars) |
| `lanProxyCidrs` | string, max 2000, **space-separated** (no commas). Each entry must be **exactly** one of the built-in ranges listed below; the list means "send these ranges through Xray instead of bypassing them". Default `""` = every range bypasses Xray. Anything else is ignored silently (the Java side only checks the characters, the native side matches whole strings). Loopback can never be listed. |
| `bypassIfaces` | array of interface names, **max 8**. An empty array means "no bypass interface". Invalid names are skipped. |

Accepted `lanProxyCidrs` values (exact strings):

- IPv4: `10.0.0.0/8` `100.64.0.0/10` `169.254.0.0/16` `172.16.0.0/12` `192.0.0.0/24` `192.0.2.0/24` `192.88.99.0/24` `192.168.0.0/16` `198.51.100.0/24` `203.0.113.0/24` `224.0.0.0/4` `240.0.0.0/4` `255.255.255.255/32`
- IPv6: `::ffff:0:0/96` `64:ff9b::/96` `100::/64` `2001::/32` `2001:10::/28` `2001:20::/28` `2001:db8::/32` `2002::/16` `fc00::/7` `fe80::/10` `ff00::/8`

Example: `"lanProxyCidrs": "192.168.0.0/16 10.0.0.0/8"`. Arbitrary CIDRs such as `10.1.0.0/16` are not supported.

### 3.3 `exclude` (Exclude apps list)

| Key | Notes |
|---|---|
| `apps` | Array of package names, max 500, invalid names skipped. |
| `mode` | `"add"` = user's list + `apps`; anything else = `"replace"` (**default**). |
| `enabled` | boolean, default `true`. Turns the Exclude-apps master switch on/off for the session. |

The top-level `exclude` request parameter (section 1) is a separate, smaller list (max 8) that is always added for the session.

### 3.4 `routing`

| Key | Notes |
|---|---|
| `domainStrategy` | `AsIs` \| `IPIfNonMatch` \| `IPOnDemand` |
| `outbounds` | **Level 4.** Array of `{name, uri}`: up to 64 extra outbounds that this request defines for its own rules, see 8.1 |
| `rules` | Array. Max 500 rules up to API level 2; **unlimited from level 3** (only the byte ceiling of the channel applies). |
| `mode` | `"prepend"` = rules go before the user's rules; anything else = `"replace"` (**default**). Only used when `rules` is present. |

Rule fields (all strings unless noted; control characters stripped):

| Field | Max length | Notes |
|---|---|---|
| `outboundTag` | 64 | `proxy`, `direct`, `block` or, from level 4, the `name` of an entry of `routing.outbounds` **in the same request**. A rule with any other tag (the user's saved nodes, policy groups, a name nobody defined) is dropped: those belong to the user. |
| `domain` | 4000 | Xray matcher syntax, e.g. `geosite:google`, `domain:example.com`. From level 3 also a **JSON array of strings** |
| `ip` | 4000 | e.g. `geoip:private`, CIDR. From level 3 also a JSON array of strings |
| `sourceIP` | | **Level 3.** Where the connection comes from: IPs / CIDRs, comma separated string or JSON array (e.g. the clients of your hotspot) |
| `sourcePort` | | **Level 3.** A port or a range such as `1000-2000` |
| `process` | | **Level 3.** Android package names (comma separated string or JSON array; `__unknown_apps__` matches apps Magic V2Ray cannot resolve). Resolved to UIDs on the device; a rule whose apps are not installed is dropped, never widened to all traffic |
| `port` | 200 | |
| `protocol` | 100 | |
| `network` | 20 | |
| `remarks` | 80 | Label shown in the Routing tab |
| `enabled` | boolean | default `true` |

### 3.5 `hosts` (Custom hosts)

| Key | Notes |
|---|---|
| `entries` | Object `domain → IP` or `domain → [IP, ...]`. Max 2000 domains and 8 IPs per domain up to API level 2; **unlimited from level 3**. IPv4 and IPv6 allowed. Invalid domains / IPs are skipped. |
| `mode` | `"merge"` = added on top of the user's hosts; anything else = `"replace"` (**default**: the user's hosts are not used during the session). |

Domain pattern: `[A-Za-z0-9*_.-]{1,253}`.

## 4. NOT overridable (dropped even if sent)

`exposeSocks*` (would open a LAN proxy), `proMode`, `shizukuShare*`, language / theme, and every key not listed above.
Routing rules pointing at saved nodes or policy groups are also refused, and so is a custom outbound that refers to the
user's nodes (`nodeid://`, also as a hop of a chain).

## 5. Behaviour and security

- **A request is only a request.** It is parked and handed to the WebUI, which shows a confirmation (or a
  notification "tap to review" when the app is in the background). Nothing is applied before the user agrees.
- **Trust.** The user can choose "Always allow" for an app (only offered for explicit intents from verified native
  apps, bound to the app's signing certificate). Such an app is **never asked again when it changes settings**: new or
  changed `overrides` are applied without a prompt (and, at level 3, so are `overridesUri` and `assets`).
  Deep links and browsers are never trustable (Android cannot say which page opened the link). Each app's requests and
  the decisions made are written to its activity log (Access permissions tab).
- **Refused when** Professional mode (hand-written `config.json`) is on, or the generated config is invalid.
- **Temporary.** Merged settings, the config, exclude list and bypass-interface file are written to a RAM/cache
  override dir only (root: tmpfs under `/dev`; non-root: app cache). The user's files are never touched. Ending the
  session (`disconnect`, notification button, tile, in-app button) deletes that dir and restarts the engine on the user's own
  setup, or stops it if it was not running before. A session never survives a reboot.
- **One session at a time.** A new connect while a session is active replaces it and keeps the original "was running" state.
- **Export app logs** during a session reports the session's node, settings, caller and `config.json`
  (see `session.txt`), with the user's own values shown for comparison.

## 6. Tips for integrators

- Send the smallest set of overrides you need: unless the user chose "Always allow" for your app, every request is confirmed, and a short list is easier to read in that dialog.
- Pass your own package in `exclude` when your app talks to a server on the same device, to avoid a traffic loop.
- Check the result through the status banner / notification; the request itself returns nothing.

## 7. API level 3 (apps only)

`api.level >= 3` when the features `overrides_unlimited`, `overrides_uri`, `custom_assets` and `connect_policygroup`
are present (test `getInfo`, never the app version). Everything above keeps working unchanged.

### 7.1 No limit on rules and hosts

`routing.rules` and `hosts.entries` take any number of entries. A rule's `domain` / `ip` may be a JSON array, and a
rule may carry `sourceIP`, `sourcePort` and `process` (3.4). What remains is a ceiling in bytes (reported in
`getInfo` as `api.limits`):

| Where the overrides travel | Ceiling |
|---|---|
| `overrides` extra / deep link | 256 KB of JSON |
| `overridesUri` (file) | 64 MB of JSON |

Only invalid entries are dropped (an `outboundTag` that is neither built in nor defined by the request, a malformed
domain or address), never because a list is long.

### 7.2 `overridesUri`: the overrides in a file

A `content://` URI of a file with the same JSON as `overrides`; it **replaces** that extra. Every URI must also be in the
intent's `ClipData` with `FLAG_GRANT_READ_URI_PERMISSION`, and the request is sent with `startActivity` or
`sendBroadcast`. A link or a browser cannot use it, and neither can a shell (it cannot grant URIs).

```java
Uri ov = FileProvider.getUriForFile(this, getPackageName() + ".files", overridesJsonFile);
Intent i = new Intent("com.huskydg.magicv2ray.action.CONNECT").setPackage("com.huskydg.magicv2ray")
        .putExtra("uri", "freedom://localhost")          // optional
        .putExtra("overridesUri", ov.toString())
        .setClipData(ClipData.newRawUri("mv", ov))
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
startActivity(i);
```

### 7.3 `assets`: custom `.dat` databases

`[{"name":"geoip.dat","uri":"content://..."}, ...]`. `name` is a bare file name ending in `.dat`
(letters, digits, `.`, `_`, `-`). Files you do not send keep working: the engine sees your `assets` first and the
user's own databases for every other name. A file is **replaced, not merged**: your `geosite.dat` is used instead of
the user's for every `geosite:` rule, including the user's own. At most 32 files, 256 MB each, 512 MB together; each
file is checked on arrival (it must look like a geo database). The confirmation dialog lists each file with its size
and the start of its SHA-256. A request waits at most 10 minutes; deny, an error or a timeout deletes the files at
once, and disconnecting, a reboot or a crash removes them from the session directory (never written to the user's
data or `location_assets`). Same URI grant rules as 7.2.

### 7.4 `policygroup://`

`policygroup://localhost/?type=<random|roundRobin|leastPing|leastLoad>&members=<urlencode(JSON array)>`: 2 to 256
members (`vless://`, `trojan://`, `ss://` ... or `nodeid://<id>`, which follows the same rules as in a chain).
Members cannot be a `chain://`, `freedom://` or another group. `leastPing` / `leastLoad` start Xray's observatory
(probes of `https://www.google.com/generate_204`). The group exists for this session only and is never saved.

## 8. API level 4

`api.level >= 4` when the features `custom_outbounds` and `dns_outbound_domain` are present (test `getInfo`, never the
app version). Everything above keeps working unchanged. `getInfo` also reports the limits of custom outbounds:

```json
"customOutbounds": { "max": 64, "namePattern": "^[A-Za-z0-9_.-]{1,32}$", "reserved": ["proxy", "direct", "block"] }
```

An older Magic V2Ray **drops `routing.outbounds` without an error**, and with it every rule that targets a custom name,
so it would connect without your routing. Always test the level (or the feature) before you send it.

### 8.1 `overrides.routing.outbounds`: your own outbounds for routing rules

```json
{ "routing": { "mode": "prepend",
    "outbounds": [ { "name": "work",   "uri": "vless://...@work.example.com:443?security=reality&...#Work" },
                   { "name": "bridge", "uri": "chain://localhost/?hopList=<urlencode(JSON array of node uris)>" },
                   { "name": "local",  "uri": "freedom://localhost" } ],
    "rules": [ { "domain": ["geosite:google"], "outboundTag": "work" },
               { "process": ["com.example.app"], "outboundTag": "bridge" } ] } }
```

| Field | Meaning |
|---|---|
| `name` | 1 to 32 characters of `A-Z a-z 0-9 _ . -`. `proxy`, `direct` and `block` (any case) are reserved. A repeated name is ignored. |
| `uri` | A node uri (`vless://`, `trojan://`, `ss://` ...), `freedom://localhost` or a `chain://` of node uris. **Not** `nodeid://` (also not as a hop of a chain) and **not** `policygroup://`. No whitespace. Max 8192 characters (a chain: 128 KB). |

- **The node of the connection is a different thing.** `uri` of the request is what `proxy` means; a custom outbound is
  reachable only by the rules of the same request, by its name. Typical use: keep the user's node for everything and send
  a few domains or apps through another server (or through `freedom://localhost` at the end of a chain).
- **Independent of the user's nodes.** A custom outbound lives in a namespace of its own: its name can never hit a node
  or policy group of the user (even one with the same name) and it cannot refer to the user's nodes. It is never saved,
  never listed among the user's nodes and is gone when the session ends.
- Up to 64 per request. A rule whose `outboundTag` is neither built in nor defined in the same request is dropped. An
  outbound that no enabled rule uses is not added to the engine config.
- **Secrets.** The server address and credentials are written only to the session's engine config; the session log keeps
  the name and the scheme. The confirmation dialog repeats the plaintext VLESS / Trojan warning for each custom outbound.
  Do not log the uri in your own app either, and do not put it in a deep link (it would end up in history and in other
  apps' logs): use the intent, or the file (`overridesUri`) for a long list.

### 8.2 `overrides.traffic.dnsOutboundDomain`

```json
{ "traffic": { "dnsOutboundDomain": "localdns, https://one.one.one.one/dns-query, 1.1.1.1" } }
```

The DNS servers used **only** to resolve the address an outbound is about to dial: the node's own domain, a chain hop,
a custom outbound of 8.1. App queries never use it. It is the same value as "DNS domain outbound" in the DNS settings of
Magic V2Ray, so it also drives the lookup it does before it connects. A string of up to 2000 characters, entries
separated by commas or spaces; `localdns` means the device's own resolvers. Empty or omitted keeps the user's setting,
which is never changed.

### 8.3 Sending it

```java
JSONObject ov = new JSONObject()
    .put("traffic", new JSONObject().put("dnsOutboundDomain", "localdns, 1.1.1.1"))
    .put("routing", new JSONObject()
        .put("mode", "prepend")
        .put("outbounds", new JSONArray().put(new JSONObject().put("name", "work").put("uri", nodeUri)))
        .put("rules", new JSONArray().put(new JSONObject()
            .put("domain", new JSONArray().put("geosite:google")).put("outboundTag", "work"))));

startActivity(new Intent("com.huskydg.magicv2ray.action.CONNECT").setPackage("com.huskydg.magicv2ray")
        .putExtra("overrides", ov.toString()));
```

The `routing` section shows in the confirmation like any other override; an app the user chose *Always allow* for is
not asked again.

This example app uses 7.1 and 7.2 (the "Magic AdBlock" button) and 8 (the "Magic Work Route" button).
