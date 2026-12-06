package com.example.magicv2raydeeplink;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.BroadcastReceiver;
import android.content.ClipData;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.util.Base64;

import androidx.core.content.FileProvider;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.nio.charset.StandardCharsets;

/**
 * THE WHOLE CLIENT SIDE of the Magic V2Ray external API (levels 2, 3 and 4), in one file. Copy this class into your own app.
 * (Everything an AI assistant or another developer needs to call the API is described here.)
 *
 * <h2>What Magic V2Ray offers</h2>
 * <pre>
 *  WHAT                    HOW                                                     NEEDS UI?
 *  ----------------------  ------------------------------------------------------  -----------------------
 *  1. Connect              startActivity(action CONNECT, extras uri/name/exclude/   yes: the user confirms
 *                          overrides)  or the deep link magicv2ray://connect?...
 *  2. Disconnect           startActivity(action DISCONNECT) or magicv2ray://disconnect   no
 *  3. Info                 ContentProvider call "getInfo"  (version, API level,     no
 *                          supported actions / features, current state)
 *  4. Am I connected?      ContentProvider call "getState"                          no
 *  5. Tell me on change    broadcast  com.huskydg.magicv2ray.event.STATE_CHANGED    no
 *                          (we listen with {@link #listen})
 *  6. Which node is in     ContentProvider call "getActiveNode" (API level 2)       first time: the user
 *     use?                 + startActivityForResult REQUEST_NODE_ACCESS             grants access
 *  7. Special connect uris freedom://localhost, nodeid://&lt;id&gt;, chain://...  (API level 2)
 *  8. Overrides in a file  extra overridesUri = content:// of a JSON file, instead   yes: the user confirms
 *     (no size/count limit) of the overrides text; rules / hosts are unlimited        (API level 3, apps only)
 *  9. Custom .dat files    extra assets = [{name, uri}] : geoip.dat / geosite.dat /   yes (API level 3,
 *                          ext:*.dat for the length of the session                    apps only)
 * 10. Policy group node    uri policygroup://localhost/?type=..&amp;members=...          yes (API level 3)
 * 11. Custom outbounds     overrides.routing.outbounds = [{name, uri}]: extra nodes   yes (API level 4)
 *                          the request defines itself; rules target them by name
 * 12. DNS for outbound      overrides.traffic.dnsOutboundDomain: the DNS servers that  yes (API level 4)
 *     domains               resolve the address an outbound dials
 * </pre>
 *
 * <h2>Level 3 in one paragraph</h2>
 * {@code api.level >= 3} (feature {@link #FEATURE_OVERRIDES_URI}, {@link #FEATURE_CUSTOM_ASSETS} ...) lifts the old
 * limits on {@code routing.rules} / {@code hosts.entries}, lets a rule carry {@code sourceIP}, {@code sourcePort} and
 * {@code process}, and lets the overrides and the .dat files travel as {@code content://} files. Files need a URI
 * grant: every URI must be in the intent's {@code ClipData} with {@code FLAG_GRANT_READ_URI_PERMISSION}
 * ({@link #connectWithFiles} does that). A deep link or a shell cannot grant URIs, so files work with an intent
 * (or a broadcast) only. {@code overridesUri} replaces the {@code overrides} extra.
 *
 * <h2>Level 4 in one paragraph</h2>
 * {@code api.level >= 4} (features {@link #FEATURE_CUSTOM_OUTBOUNDS}, {@link #FEATURE_DNS_OUTBOUND_DOMAIN}) adds two
 * things, both inside {@code overrides}, so they travel like any other override (intent text, file, deep link):
 * <ul>
 *   <li>{@code routing.outbounds}: up to {@code api.customOutbounds.max} (64) extra outbounds
 *       {@code {name, uri}} that exist only for this request's routing rules. {@code name} is 1 to 32 characters of
 *       {@code A-Za-z0-9_.-} ({@code proxy}, {@code direct}, {@code block} are reserved, any case); {@code uri} is a
 *       node link, {@code freedom://localhost} or a {@code chain://} of node links, never {@code nodeid://} (also not
 *       as a hop) and never {@code policygroup://}. A rule's {@code outboundTag} may then be that name. They are
 *       independent of the user's nodes, never saved, and gone when the session ends. A rule whose tag is not defined
 *       in the same request is dropped, and an outbound no enabled rule uses is not added to the engine.</li>
 *   <li>{@code traffic.dnsOutboundDomain}: a string (max 2000) of DNS servers separated by commas or spaces,
 *       {@code localdns} = the device's resolvers. Used only to resolve the address an outbound dials, never an
 *       app's own queries.</li>
 * </ul>
 * Test {@link Info#supportsCustomOutbounds()} first: an older Magic V2Ray would drop {@code routing.outbounds}
 * silently, and every rule that targets a custom name with it, so the session would connect without your routing.
 * See {@link CustomOutboundOverrides} and {@link #connectByIntent(Activity, String, String, String)}.
 *
 * <h2>The rules you must know</h2>
 * <ol>
 *   <li><b>Android 11+ package visibility.</b> Your manifest needs
 *       {@code <queries><package android:name="com.huskydg.magicv2ray"/></queries>}, or every call below
 *       behaves as if Magic V2Ray were not installed.</li>
 *   <li><b>A connect is only a request.</b> The user always confirms it. The server of an external session is
 *       temporary: the user's own nodes and settings are never changed.</li>
 *   <li><b>API level.</b> Info and state events exist from API level 1, nodes and the special uris from level 2
 *       ({@link Info#apiLevel}). An older Magic V2Ray has no provider: {@link #info} then reports
 *       {@code apiLevel == 0}. Test {@link Info#has(String)} for a feature, never the app's version number.</li>
 *   <li><b>Never call {@link #info} / {@link #state} / {@link #activeNode} on the main thread.</b> In root mode
 *       Magic V2Ray may have to ask the root service (up to a few seconds).</li>
 *   <li><b>Events can arrive twice</b> (once as a normal broadcast, once addressed to your package). {@link #listen}
 *       removes the duplicates for you; do the same if you write your own receiver (key: {@code seq + time}).</li>
 *   <li><b>No event if Magic V2Ray itself is killed</b> (non-root mode: the VPN dies with it). If that matters,
 *       also call {@link #state} now and then.</li>
 *   <li>The data carries no server address and no settings, only the state. Nodes are readable only after the user
 *       allowed this app; the default level ("anonymous") hands out {@code nodeid://<id>} instead of the real link.</li>
 * </ol>
 *
 * <h2>Connect: two ways, same result</h2>
 * <ul>
 *   <li>explicit intent ({@link #connectByIntent}): Android tells Magic V2Ray which app asked, so the user may choose
 *       "Always trust this app". That also makes Magic V2Ray send the state events straight to this app's package, and
 *       it is the only way to use {@code nodeid://};</li>
 *   <li>deep link ({@link #connectByLink}): works for websites too, but is always confirmed, the caller is unknown
 *       and {@code nodeid://} is refused (so this client then sends no uri and the selected node is kept).</li>
 * </ul>
 * Both carry {@link DnsOverrides#JSON} as {@code overrides}: while connected, Hijack DNS is on and the Proxy DNS is
 * {@code https://9.9.9.9/dns-query}. A request with overrides is always confirmed. The {@code uri} may be left out
 * when overrides are given: the node the user selected is then used.
 *
 * <h2>Typical flow of an app (this example does exactly this)</h2>
 * <pre>
 *  1. new Thread(() -> info = MagicV2Ray.info(ctx)).start();      // installed? version? apiLevel &gt;= 2?
 *  2. new Thread(() -> node = MagicV2Ray.activeNode(ctx)).start(); // status "permission_required"?
 *       -&gt; MagicV2Ray.requestNodeAccess(activity, CODE), wait for onActivityResult, ask again
 *  3. uri = NodePicker.pick(node.connected, node.source, node.uri)  // the node in use, else freedom://localhost
 *  4. MagicV2Ray.connectByIntent(activity, uri, name);             // user confirms
 *  5. receiver = MagicV2Ray.listen(context, event -&gt; { ... });    // event.connected == false -&gt; it ended
 *  6. to stop yourself: MagicV2Ray.disconnect(activity)
 *  7. MagicV2Ray.unlisten(context, receiver);
 * </pre>
 */
final class MagicV2Ray {

    // ------------------------------------------------------------------ names of the API

    /** Package of Magic V2Ray. */
    static final String PKG = "com.huskydg.magicv2ray";

    /** Activity action: ask for a connection. Extras: uri (String, optional with overrides), name (String), exclude (String[]), overrides (JSON String). */
    static final String ACTION_CONNECT = "com.huskydg.magicv2ray.action.CONNECT";
    /** Activity action: end the external session (no extras, no confirmation). */
    static final String ACTION_DISCONNECT = "com.huskydg.magicv2ray.action.DISCONNECT";

    /** Authority of the read-only provider that answers {@link #METHOD_INFO} and {@link #METHOD_STATE}. */
    static final String AUTHORITY = "com.huskydg.magicv2ray.api";
    private static final Uri PROVIDER = Uri.parse("content://" + AUTHORITY);
    /** Observe this Uri with a ContentObserver to learn that the state changed (then call {@link #state}). */
    static final Uri STATE_URI = Uri.parse("content://" + AUTHORITY + "/state");
    /** provider.call(): version, API level, features and state. Bundle: json, versionName, versionCode, apiLevel, mode, connected, known. */
    static final String METHOD_INFO = "getInfo";
    /** provider.call(): only the state. Bundle: json, connected, known, mode. */
    static final String METHOD_STATE = "getState";
    /** provider.call() (API level 2): the node in use. Bundle: status, level, json, connected, source. Needs the user's permission. */
    static final String METHOD_ACTIVE_NODE = "getActiveNode";
    /** Activity action (API level 2): asks the user to let this app read nodes. Start it with startActivityForResult. */
    static final String ACTION_REQUEST_NODE_ACCESS = "com.huskydg.magicv2ray.action.REQUEST_NODE_ACCESS";

    /** Broadcast sent on every connect / disconnect, see {@link StateEvent}. */
    static final String EVENT_STATE_CHANGED = "com.huskydg.magicv2ray.event.STATE_CHANGED";

    /** Feature names found in {@code api.features} of the info JSON. */
    static final String FEATURE_INFO = "info";
    static final String FEATURE_STATE_EVENTS = "state_events";
    static final String FEATURE_NODES = "nodes";
    static final String FEATURE_NODE_ACCESS_REQUEST = "node_access_request";
    static final String FEATURE_CONNECT_FREEDOM = "connect_freedom";
    static final String FEATURE_CONNECT_NODEID = "connect_nodeid";
    /** API level 3. */
    static final String FEATURE_OVERRIDES_UNLIMITED = "overrides_unlimited";
    static final String FEATURE_OVERRIDES_URI = "overrides_uri";
    static final String FEATURE_CUSTOM_ASSETS = "custom_assets";
    static final String FEATURE_CONNECT_POLICYGROUP = "connect_policygroup";
    /** API level 4. */
    static final String FEATURE_CUSTOM_OUTBOUNDS = "custom_outbounds";
    static final String FEATURE_DNS_OUTBOUND_DOMAIN = "dns_outbound_domain";

    /** Extras of the connect intent added by API level 3. */
    static final String EXTRA_OVERRIDES_URI = "overridesUri";
    static final String EXTRA_ASSETS = "assets";

    private MagicV2Ray() {
    }

    // ------------------------------------------------------------------ 3. info

    /**
     * What {@link #info} learned about the installed Magic V2Ray.
     * <ul>
     *   <li>{@code installed == false}: not installed (or hidden from us: see rule 1 above);</li>
     *   <li>{@code installed && apiLevel == 0}: installed but older than API level 1 (no info, no events);</li>
     *   <li>{@code apiLevel >= 1}: everything else is filled in.</li>
     * </ul>
     */
    static final class Info {
        boolean installed;
        String versionName = "";
        long versionCode;
        /** 0 = too old for info / events. Grows when the API gets new things. */
        int apiLevel;
        /** "root" or "nonroot". */
        String mode = "";
        /** True while the proxy runs. Only meaningful when {@link #stateKnown}. */
        boolean connected;
        /** False in root mode when the state could not be read (no root granted, service not running). */
        boolean stateKnown;
        /** Is an external session (a connect from an app) active, and who started it. */
        boolean sessionActive;
        String sessionName = "";
        String sessionCaller = "";
        /** The complete answer, for anything not exposed as a field (api.actions, api.schemes, api.overrides ...). */
        JSONObject raw = new JSONObject();

        /** True if {@code api.features} of the answer lists {@code feature} (e.g. {@link #FEATURE_STATE_EVENTS}). */
        boolean has(String feature) {
            JSONObject api = raw.optJSONObject("api");
            JSONArray f = api == null ? null : api.optJSONArray("features");
            for (int i = 0; f != null && i < f.length(); i++) {
                if (feature.equals(f.optString(i))) return true;
            }
            return false;
        }

        /** True when overrides may travel as a file: API level 3 and feature {@code overrides_uri}. */
        boolean supportsOverridesFile() {
            return apiLevel >= 3 && has(FEATURE_OVERRIDES_URI);
        }

        /** {@code api.limits.<key>} of the answer (e.g. {@code overridesFileBytes}, {@code assetFiles}), "" if unknown. */
        String limit(String key) {
            JSONObject api = raw.optJSONObject("api");
            JSONObject l = api == null ? null : api.optJSONObject("limits");
            return l == null ? "" : l.optString(key);
        }

        /** True when {@code overrides.routing.outbounds} is understood: API level 4 and feature {@code custom_outbounds}. */
        boolean supportsCustomOutbounds() {
            return apiLevel >= 4 && has(FEATURE_CUSTOM_OUTBOUNDS);
        }

        /** True when {@code overrides.traffic.dnsOutboundDomain} is understood (API level 4). */
        boolean supportsDnsOutboundDomain() {
            return apiLevel >= 4 && has(FEATURE_DNS_OUTBOUND_DOMAIN);
        }

        /** {@code api.customOutbounds.<key>} of the answer ({@code max}, {@code namePattern}), "" if unknown. */
        String customOutbounds(String key) {
            JSONObject api = raw.optJSONObject("api");
            JSONObject l = api == null ? null : api.optJSONObject("customOutbounds");
            return l == null ? "" : l.optString(key);
        }

        /** One line about the level 4 features, e.g. "API level 4: custom outbounds (max 64), dnsOutboundDomain". */
        String level4() {
            if (apiLevel < 4) return "API level 4 features: not available";
            String max = customOutbounds("max");
            return "API level 4: custom outbounds" + (max.isEmpty() ? "" : " (max " + max + ")")
                    + (has(FEATURE_DNS_OUTBOUND_DOMAIN) ? ", dnsOutboundDomain" : "");
        }

        /** One line about the level 3 features, e.g. "API 3: overridesUri (max 64 MB), assets, policygroup". */
        String level3() {
            if (apiLevel < 3) return "API level 3 features: not available";
            long bytes = 0;
            try {
                bytes = Long.parseLong(limit("overridesFileBytes"));
            } catch (NumberFormatException ignored) {
                // keep 0: the limit is not shown
            }
            return "API level 3: overridesUri" + (bytes > 0 ? " (max " + bytes / (1024 * 1024) + " MB)" : "")
                    + (has(FEATURE_CUSTOM_ASSETS) ? ", assets" : "")
                    + (has(FEATURE_CONNECT_POLICYGROUP) ? ", policygroup" : "");
        }

        /** One line for a status label, e.g. "Magic V2Ray v2.5-alpha (API 1, root) - connected". */
        String summary() {
            if (!installed) return "Magic V2Ray is not installed";
            if (apiLevel < 1) return "Magic V2Ray " + versionName + " (too old: no info / state events)";
            return "Magic V2Ray " + versionName + " (API " + apiLevel + ", " + mode + ") - "
                    + (!stateKnown ? "state unknown" : connected ? "connected" : "not connected")
                    + (sessionActive ? ", session \"" + sessionName + "\"" : "");
        }
    }

    /**
     * Asks Magic V2Ray for its version, API level and current state ({@link #METHOD_INFO}).
     * BLOCKS (see rule 4): call it from a background thread. Never returns null and never throws.
     */
    static Info info(Context c) {
        Info out = new Info();
        try {
            PackageInfo pi = c.getPackageManager().getPackageInfo(PKG, 0);
            out.installed = true;
            out.versionName = pi.versionName == null ? "" : pi.versionName;
        } catch (PackageManager.NameNotFoundException e) {
            return out;
        }
        Bundle b = callProvider(c, METHOD_INFO);
        if (b == null) return out;                      // installed, but it has no provider: older than API level 1
        try {
            JSONObject j = new JSONObject(b.getString("json", "{}"));
            out.raw = j;
            out.versionName = j.optString("versionName", out.versionName);
            out.versionCode = j.optLong("versionCode");
            out.apiLevel = j.optJSONObject("api") == null ? 0 : j.getJSONObject("api").optInt("level");
            out.mode = j.optString("mode");
            JSONObject st = j.optJSONObject("state");
            if (st != null) {
                out.connected = st.optBoolean("connected");
                out.stateKnown = st.optBoolean("known");
                JSONObject s = st.optJSONObject("session");
                if (s != null) {
                    out.sessionActive = s.optBoolean("active");
                    out.sessionName = s.optString("name");
                    out.sessionCaller = s.optString("caller");
                }
            }
        } catch (Exception ignored) {
            // an answer we cannot read: keep what we have
        }
        return out;
    }

    /**
     * Cheap "is the proxy up right now?" ({@link #METHOD_STATE}). BLOCKS, background thread only.
     * @return TRUE / FALSE, or null when Magic V2Ray cannot say (not installed, too old, state unknown)
     */
    static Boolean state(Context c) {
        Bundle b = callProvider(c, METHOD_STATE);
        if (b == null || !b.getBoolean("known")) return null;
        return b.getBoolean("connected");
    }

    private static Bundle callProvider(Context c, String method) {
        try {
            return c.getContentResolver().call(PROVIDER, method, null, null);
        } catch (RuntimeException e) {
            // IllegalArgumentException: no such provider (old Magic V2Ray / not visible); SecurityException, DeadObject ...
            return null;
        }
    }

    // ------------------------------------------------------------------ 6. the node in use (API level 2)

    /** What {@link #activeNode} learned. */
    static final class ActiveNode {
        /** "ok", "permission_required", "unknown_caller", "unavailable", or "unsupported" (Magic V2Ray older than level 2 / not installed). */
        String status = "unsupported";
        /** Only meaningful when {@code status == "ok"}. */
        boolean connected;
        /** "session" (an app set it for a while), "selected" (the user's own pick) or "direct" (the built-in no-proxy node). */
        String source = "";
        /** {@code nodeid://<id>} at the anonymous level, the real link at the full level, {@code freedom://localhost} for direct. */
        String uri = "";
        String name = "";

        boolean ok() {
            return "ok".equals(status);
        }

        boolean permissionRequired() {
            return "permission_required".equals(status);
        }
    }

    /**
     * Asks which node Magic V2Ray is using ({@link #METHOD_ACTIVE_NODE}). BLOCKS: background thread only.
     * Never returns null and never throws. When {@code status} is {@code permission_required}, call
     * {@link #requestNodeAccess} from an Activity and ask again after it returned RESULT_OK.
     */
    static ActiveNode activeNode(Context c) {
        ActiveNode out = new ActiveNode();
        Bundle b = callProvider(c, METHOD_ACTIVE_NODE);
        if (b == null) return out;                      // no provider / older than API level 2
        String status = b.getString("status");
        if (status == null) return out;                 // a level-1 provider answers an unknown method with null
        out.status = status;
        if (!out.ok()) return out;
        try {
            JSONObject j = new JSONObject(b.getString("json", "{}"));
            out.connected = j.optBoolean("connected");
            out.source = j.optString("source");
            JSONObject n = j.optJSONObject("node");
            if (n != null) {
                out.uri = n.optString("uri");
                out.name = n.optString("name");
            }
        } catch (Exception e) {
            out.status = "unavailable";
        }
        return out;
    }

    /**
     * Opens Magic V2Ray's permission dialog (anonymous info by default). It MUST be startActivityForResult: that is
     * how Magic V2Ray learns who is asking. The result is RESULT_OK when granted; extras: granted, level, persistent.
     * We ask for the anonymous level on purpose: {@code nodeid://<id>} is enough to connect, no credentials needed.
     */
    static boolean requestNodeAccess(Activity a, int requestCode) {
        try {
            a.startActivityForResult(new Intent(ACTION_REQUEST_NODE_ACCESS).setPackage(PKG), requestCode);
            return true;
        } catch (ActivityNotFoundException e) {
            return false;
        }
    }

    // ------------------------------------------------------------------ 5. state events

    /**
     * One {@link #EVENT_STATE_CHANGED} broadcast. Read with {@link #parse(Intent)}.
     * Extras on the wire: state, connected, reason, session, sessionName, caller, mode, time, seq.
     */
    static final class StateEvent {
        /** true = the proxy is up, false = it went down (this is the "Magic V2Ray disconnected" signal). */
        boolean connected;
        /**
         * Why: "started", "session_started" (up, a session is the cause), "session_ended" (the external session ended),
         * "stopped" (stopped normally), "error" (engine failed / VPN permission revoked), "crashed". Treat unknown
         * values like "stopped": new reasons may be added.
         */
        String reason = "";
        /** An external session (a connect from an app) is involved in this change. */
        boolean session;
        /** Name of that session, as given in the {@code name} extra of the connect (or the app's label). */
        String sessionName = "";
        /** Package that started the session, "" when Magic V2Ray could not tell (deep link, old Android). */
        String caller = "";
        /** "root" or "nonroot". */
        String mode = "";
        /** System.currentTimeMillis() of Magic V2Ray when it happened. */
        long time;
        /** Counter, grows with every event of one Magic V2Ray process. With {@link #time} it identifies an event. */
        long seq;

        @Override
        public String toString() {
            return (connected ? "connected" : "disconnected") + " (" + reason + ")"
                    + (session ? ", session \"" + sessionName + "\"" : "");
        }
    }

    /** Receives events from {@link #listen}. Called on the main thread. */
    interface Listener {
        void onState(StateEvent event);
    }

    /** The event inside {@code i}, or null when {@code i} is not a state event. */
    static StateEvent parse(Intent i) {
        if (i == null || !EVENT_STATE_CHANGED.equals(i.getAction())) return null;
        StateEvent e = new StateEvent();
        e.connected = i.getBooleanExtra("connected", false);
        e.reason = nz(i.getStringExtra("reason"));
        e.session = i.getBooleanExtra("session", false);
        e.sessionName = nz(i.getStringExtra("sessionName"));
        e.caller = nz(i.getStringExtra("caller"));
        e.mode = nz(i.getStringExtra("mode"));
        e.time = i.getLongExtra("time", 0);
        e.seq = i.getLongExtra("seq", 0);
        return e;
    }

    private static String nz(String s) {
        return s == null ? "" : s;
    }

    /**
     * Starts listening for state events. Keep the returned receiver and give it to {@link #unlisten} when you stop
     * caring (e.g. in the service's onDestroy). It lives as long as {@code c}: register it in an Activity's onStart / unregister in onStop, or in a Service for a longer time.
     *
     * <p>Duplicates (the same event as a normal broadcast and as one addressed to this package) are dropped.
     * The listener runs on the main thread.
     */
    static BroadcastReceiver listen(Context c, final Listener listener) {
        BroadcastReceiver r = new BroadcastReceiver() {
            private long lastSeq = -1, lastTime = -1;

            @Override
            public void onReceive(Context ctx, Intent i) {
                StateEvent e = parse(i);
                if (e == null) return;
                if (e.seq == lastSeq && e.time == lastTime) return;     // second copy of the same event
                lastSeq = e.seq;
                lastTime = e.time;
                listener.onState(e);
            }
        };
        IntentFilter f = new IntentFilter(EVENT_STATE_CHANGED);
        // The sender is another app: the receiver must be exported (the flag exists from Android 13).
        if (Build.VERSION.SDK_INT >= 33) c.registerReceiver(r, f, Context.RECEIVER_EXPORTED);
        else c.registerReceiver(r, f);
        return r;
    }

    /** Stops {@link #listen}. Safe to call twice. */
    static void unlisten(Context c, BroadcastReceiver r) {
        if (r == null) return;
        try {
            c.unregisterReceiver(r);
        } catch (IllegalArgumentException ignored) {
            // already unregistered
        }
    }

    // ------------------------------------------------------------------ 1. connect

    /** True if Magic V2Ray is installed and new enough to know the connect API. Main thread is fine (no provider call). */
    static boolean available(Activity a) {
        Intent i = new Intent(ACTION_CONNECT).setPackage(PKG);
        return i.resolveActivity(a.getPackageManager()) != null;
    }

    /**
     * Connect with an explicit intent. Magic V2Ray shows a confirmation, then routes the device through {@code uri}
     * with the {@link DnsOverrides} applied for the length of the session.
     * @param uri  node to use: {@code nodeid://<id>}, a node link, or {@link NodePicker#FREEDOM}; {@code null} = send no
     *             uri, the node the user selected keeps being used (allowed because overrides are sent)
     * @param name label shown in Magic V2Ray (status chip, notification) and reported back as {@code sessionName}
     */
    static boolean connectByIntent(Activity a, String uri, String name) {
        return connectByIntent(a, uri, name, DnsOverrides.JSON);
    }

    /**
     * Same, with the overrides of your choice (API level 4 example: {@link CustomOutboundOverrides#json(String)}).
     * The JSON may be up to 256 KB; for more, put it in a file and use {@link #connectWithFiles}.
     * Custom outbounds (API level 4) go through here or through the file: test {@link Info#supportsCustomOutbounds()}
     * first. Not for a deep link of a website: the node of an outbound is a secret you should not put in a URL.
     *
     * @param overridesJson the {@code overrides} JSON text, sent as the extra {@code overrides}
     */
    static boolean connectByIntent(Activity a, String uri, String name, String overridesJson) {
        Intent i = new Intent(ACTION_CONNECT)
                .setPackage(PKG)
                .putExtra("name", name)
                // Intent / broadcast: the extra is the JSON text itself.
                .putExtra("overrides", overridesJson);
        // No local server any more, so nothing has to be kept out of the VPN (no "exclude" extra).
        if (uri != null) i.putExtra("uri", uri);
        return start(a, i);
    }

    /**
     * Same as {@link #connectByIntent} through the deep link (always confirmed; Magic V2Ray cannot tell who called).
     * {@code nodeid://} is refused for a link, so such a uri is not sent and the selected node is kept.
     */
    static boolean connectByLink(Activity a, String uri, String name) {
        Uri.Builder b = new Uri.Builder().scheme("magicv2ray").authority("connect")
                .appendQueryParameter("name", name)
                // Deep link: base64url (no padding, no wrapping) of the JSON.
                .appendQueryParameter("overrides", Base64.encodeToString(
                        DnsOverrides.JSON.getBytes(StandardCharsets.UTF_8),
                        Base64.URL_SAFE | Base64.NO_WRAP | Base64.NO_PADDING));
        if (uri != null && NodePicker.usableInLink(uri)) b.appendQueryParameter("uri", uri);   // the value is URL-encoded
        return start(a, new Intent(Intent.ACTION_VIEW, b.build()).setPackage(PKG));
    }

    // ------------------------------------------------------------------ 1b. connect with files (API level 3)

    /** A custom geo database for the session: {@code name} is a bare file name ending in .dat, {@code uri} a content:// URI you own. */
    static final class Asset {
        final String name;
        final Uri uri;

        Asset(String name, Uri uri) {
            this.name = name;
            this.uri = uri;
        }
    }

    /**
     * {@code content://} URI of a file under this app's {@code cache/overrides/} folder (see res/xml/file_paths.xml),
     * served by the FileProvider declared in the manifest. Magic V2Ray can open it only through the grant that
     * {@link #connectWithFiles} puts on the intent.
     */
    static Uri shareFile(Context c, File f) {
        return FileProvider.getUriForFile(c, c.getPackageName() + ".files", f);
    }

    /**
     * Connect (API level 3) with the overrides in a file and/or custom .dat files. Magic V2Ray shows its confirmation
     * (it lists each .dat file with its size and the start of its SHA-256), then reads the files; a deny, an error or
     * a 10 minute timeout deletes its copy. Test {@link Info#supportsOverridesFile()} first: an older Magic V2Ray
     * would ignore the extras and connect without them.
     *
     * @param uri            node: {@code nodeid://<id>}, a node link, {@code freedom://localhost} ... or {@code null} to keep the selected node
     * @param overridesFile  content:// URI of a file with the same JSON as the {@code overrides} extra (it replaces that extra), or null
     * @param assets         custom geoip.dat / geosite.dat / ext: files, may be empty. Files not sent keep the user's own
     * @return false when nothing was given to send, or Magic V2Ray cannot be started
     */
    static boolean connectWithFiles(Activity a, String uri, String name, Uri overridesFile, Asset... assets) {
        Intent i = new Intent(ACTION_CONNECT).setPackage(PKG).putExtra("name", name);
        if (uri != null) i.putExtra("uri", uri);
        // EVERY uri used in the extras must also be in the ClipData, or Magic V2Ray refuses it.
        ClipData clip = null;
        if (overridesFile != null) {
            i.putExtra(EXTRA_OVERRIDES_URI, overridesFile.toString());
            clip = ClipData.newRawUri("magicv2ray", overridesFile);
        }
        if (assets != null && assets.length > 0) {
            JSONArray list = new JSONArray();
            try {
                for (Asset s : assets) {
                    list.put(new JSONObject().put("name", s.name).put("uri", s.uri.toString()));
                    if (clip == null) clip = ClipData.newRawUri("magicv2ray", s.uri);
                    else clip.addItem(new ClipData.Item(s.uri));
                }
            } catch (JSONException e) {
                return false;
            }
            i.putExtra(EXTRA_ASSETS, list.toString());
        }
        if (clip == null) return false;
        i.setClipData(clip);
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        return start(a, i);
    }

    // ------------------------------------------------------------------ 2. disconnect

    /** Ends the external session (the user's own node and settings come back). */
    static boolean disconnect(Activity a) {
        return start(a, new Intent(ACTION_DISCONNECT).setPackage(PKG));
    }

    private static boolean start(Activity a, Intent i) {
        try {
            a.startActivity(i);
            return true;
        } catch (ActivityNotFoundException e) {
            return false;
        }
    }
}
