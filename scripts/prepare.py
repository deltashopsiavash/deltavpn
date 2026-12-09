from pathlib import Path
import shutil, re, sys, os, json
from urllib.parse import urlsplit
import xml.etree.ElementTree as ET

root = Path(sys.argv[1]).resolve()
overlay = Path(__file__).resolve().parents[1] / "delta"
app = root / "V2rayNG/app"
src = app / "src/main/java/com/v2ray/ang"
(src / "delta").mkdir(exist_ok=True)
for name in ("SubscriptionPolicy.kt", "DeltaSubscriptions.kt", "DeltaAccountApi.kt", "DeltaSessionStore.kt", "DeltaRefreshCursor.kt", "DeltaTraffic.kt", "DeltaTrafficView.kt", "DeltaPowerButton.kt", "DeltaSecurity.kt"):
    shutil.copy2(overlay / name, src / "delta" / name)
shutil.copy2(overlay / "MainActivity.kt", src / "ui/main/MainActivity.kt")
shutil.copy2(overlay / "DeltaTileService.kt", src / "service/QSTileService.kt")
endpoint = os.environ.get("DELTA_APP_API_URL", "").strip() or "https://bot.deltajanebishop.ir/deltabotvps/delta_app_api.php"
if endpoint:
    u = urlsplit(endpoint)
    assert u.scheme == "https" and u.hostname and not u.username and not u.password and not u.query and not u.fragment and u.path.endswith("/delta_app_api.php")
    assert "$" not in endpoint and all(ord(c) >= 32 for c in endpoint)
(src / "delta" / "DeltaEndpoint.kt").write_text("package com.v2ray.ang.delta\nobject DeltaEndpoint { const val URL = " + json.dumps(endpoint) + " }\n")
if not endpoint:
    print("WARNING: DELTA_APP_API_URL is unset; login disabled in this preview.")

# Reuse the same upstream parsers as v2rayNG without enabling nested URL imports.
manager = src / "handler/AngConfigManager.kt"
code = manager.read_text()
anchor = "object AngConfigManager {"
assert anchor in code
code = code.replace(anchor, anchor + """
    fun importTrustedDeltaPayload(payload: String, subid: String, custom: Boolean, append: Boolean = false): Int {
        return if (custom) parseCustomConfigServer(payload, subid, append)
        else parseBatchConfig(payload, subid, append)
    }
""", 1)
manager.write_text(code)
# Acknowledge ordered state registration only when the daemon actually handles it.
service_manager = src / "core/CoreServiceManager.kt"
state_code = service_manager.read_text()
state_anchor = "AppConfig.MSG_REGISTER_CLIENT -> {"
assert state_code.count(state_anchor) == 1
state_code = state_code.replace(state_anchor, state_anchor + "\n                    if (isOrderedBroadcast) resultCode = Activity.RESULT_OK\n                    (serviceControl.getService() as? com.v2ray.ang.service.CoreVpnService)?.reportDeltaSecurity()", 1)
assert "private fun reloadCore(): Boolean {" in state_code
state_code = state_code.replace("private fun reloadCore(): Boolean {", "fun reloadDeltaSubscription(): Boolean = reloadCore()\n\n    private fun reloadCore(): Boolean {", 1)
service_manager.write_text(state_code)


# One real Xray counter reader for dashboard and optional notification.
# Outbound statistics are destructive reads; keep them enabled in the runtime
# configuration independently of the user's notification display preference.
def replace_exact(value, old, new):
    assert value.count(old) == 1, old
    return value.replace(old, new, 1)

state_code = service_manager.read_text()
state_code = replace_exact(state_code, "object CoreServiceManager {", """object CoreServiceManager {
    private val deltaStatsLock = Any()
    @Volatile private var deltaStatsReady = false
    @Volatile private var deltaStatsEpoch = 0L

    private fun invalidateDeltaTraffic(): Long = synchronized(deltaStatsLock) {
        deltaStatsReady = false
        ++deltaStatsEpoch
    }

    fun deltaTrafficGeneration(): Long =
        if (deltaStatsReady) deltaStatsEpoch else -1L

    // HEV sends packets to the configured local SOCKS port. For custom JSON,
    // normalize only an unambiguous SOCKS inbound; preserve its routing tag,
    // sniffing, and all remote outbounds. Never open a LAN listener.
    private fun deltaNormalizeLocalSocks(raw:String, custom:Boolean):String {
        if(!custom || !SettingsManager.isUsingHevTun())return raw
        val root=com.google.gson.JsonParser.parseString(raw).asJsonObject
        val inbounds=root.getAsJsonArray("inbounds") ?: return raw
        val socks=inbounds.mapNotNull{it.takeIf{v->v.isJsonObject}?.asJsonObject}
            .filter{it.get("protocol")?.asString=="socks"}
        val port=SettingsManager.getSocksPort()
        val target=socks.firstOrNull{it.get("port")?.asString==port.toString()} ?: socks.singleOrNull() ?: return raw
        if(inbounds.any{it.isJsonObject&&it.asJsonObject!==target&&it.asJsonObject.get("port")?.asString==port.toString()})return raw
        val settings=target.get("settings")?.takeIf{it.isJsonObject}?.asJsonObject
            ?:com.google.gson.JsonObject().also{target.add("settings",it)}
        val user=SettingsManager.getSocksUsername()
        val pass=SettingsManager.getSocksPassword()
        // Never downgrade a custom inbound that explicitly requires authentication.
        if(settings.get("auth")?.asString=="password"&&(user.isNullOrEmpty()||pass.isNullOrEmpty()))return raw
        target.addProperty("listen","127.0.0.1")
        target.addProperty("port",port)
        settings.addProperty("udp",true)
        if(!user.isNullOrEmpty()&&!pass.isNullOrEmpty()){
            settings.addProperty("auth","password")
            settings.add("accounts",com.google.gson.JsonArray().apply{
                add(com.google.gson.JsonObject().apply{addProperty("user",user);addProperty("pass",pass)})
            })
        }else{
            settings.addProperty("auth","noauth")
            settings.remove("accounts")
        }
        return root.toString()
    }

    private fun deltaTrafficConfig(raw: String): String {
        val json = com.google.gson.JsonParser.parseString(raw).asJsonObject
        if (!json.has("stats") || !json.get("stats").isJsonObject)
            json.add("stats", com.google.gson.JsonObject())
        val policy = json.get("policy")?.takeIf { it.isJsonObject }?.asJsonObject
            ?: com.google.gson.JsonObject().also { json.add("policy", it) }
        val system = policy.get("system")?.takeIf { it.isJsonObject }?.asJsonObject
            ?: com.google.gson.JsonObject().also { policy.add("system", it) }
        system.addProperty("statsOutboundUplink", true)
        system.addProperty("statsOutboundDownlink", true)
        return json.toString()
    }
""")
state_code = replace_exact(state_code, "        coreController.startLoop(result.content, tunFd)", """        val deltaEpoch = invalidateDeltaTraffic()
        coreController.startLoop(deltaTrafficConfig(deltaNormalizeLocalSocks(result.content, config.configType == com.v2ray.ang.enums.EConfigType.CUSTOM)), tunFd)
        synchronized(deltaStatsLock) {
            if (deltaStatsEpoch == deltaEpoch && isRunning()) deltaStatsReady = true
        }""")
state_code = replace_exact(state_code, "    fun stopCoreLoop(): Boolean {", """    fun stopCoreLoop(): Boolean {
        invalidateDeltaTraffic()
        NotificationManager.stopSpeedNotification()""")
state_code = replace_exact(state_code, "            isReloading = true\n", "            isReloading = true\n            invalidateDeltaTraffic()\n")
state_code = replace_exact(state_code, "    fun queryAllOutboundTrafficStats(): List<OutboundTrafficStat> {", "    fun queryAllOutboundTrafficStats(): List<OutboundTrafficStat> = synchronized(deltaStatsLock) {")
state_code = replace_exact(state_code, "        if (!isRunning()) return emptyList()", "        if (!deltaStatsReady || !isRunning()) return@synchronized emptyList()")
state_code = replace_exact(state_code, "//        LogUtil.d(AppConfig.TAG, \"Queried outbound traffic stats: $result\")\n        return result", "        result")
# Refresh the shared sampler when the UI registers, without starting a second reader.
state_code = replace_exact(state_code, '                        MessageHelper.sendMsg2UI(serviceControl.getService(), AppConfig.MSG_STATE_RUNNING, "")', '                        NotificationManager.startSpeedNotification()\n                        MessageHelper.sendMsg2UI(serviceControl.getService(), AppConfig.MSG_STATE_RUNNING, "")')
service_manager.write_text(state_code)

notification = src / "handler/NotificationManager.kt"
notice = notification.read_text()
# Keep the required VPN foreground notification; remove all upstream V branding.
for upstream_icon in ("ic_stat_name", "ic_stat_proxy", "ic_stat_direct"):
    assert "R.drawable."+upstream_icon in notice
    notice = notice.replace("R.drawable."+upstream_icon, "R.drawable.delta_stat")
helper = src / "helper/NotificationHelper.kt"
helper.write_text(replace_exact(helper.read_text(), "R.drawable.ic_stat_name", "R.drawable.delta_stat"))
notice = replace_exact(notice, "    private const val QUERY_INTERVAL_MS = 3000L", """    private val deltaTrafficThread = android.os.HandlerThread("DeltaTraffic").apply { start() }
    private val deltaTrafficHandler = android.os.Handler(deltaTrafficThread.looper)
    private val deltaNoticeHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private val deltaTrafficWindow = com.v2ray.ang.delta.DeltaTrafficWindow()
    @Volatile private var deltaSampling = false
    @Volatile private var deltaSampleGeneration = 0L
    private var deltaLastNotificationAt = 0L
    private val deltaTrafficTick = object : Runnable {
        override fun run() {
            if (!deltaSampling) return
            try { deltaReadTraffic() } catch (_: Exception) {
                deltaTrafficWindow.reset()
                deltaSendTraffic(android.os.SystemClock.elapsedRealtime(), 0L, 0L)
            }
            if (deltaSampling) deltaTrafficHandler.postDelayed(this, com.v2ray.ang.delta.DeltaTraffic.INTERVAL_MS)
        }
    }""")
notice = replace_exact(notice, "    private var lastQueryTime = 0L\n", "")
notice = replace_exact(notice, "    private var speedNotificationJob: Job? = null\n", "")
start = notice.index("    fun startSpeedNotification() {")
end = notice.index("\n    /**", start)
notice = notice[:start] + """    fun startSpeedNotification() {
        deltaTrafficHandler.post {
            if (!CoreServiceManager.isRunning() || deltaSampling) return@post
            deltaSampling = true
            deltaSampleGeneration++
            deltaTrafficWindow.reset()
            deltaLastNotificationAt = 0L
            deltaTrafficHandler.removeCallbacks(deltaTrafficTick)
            deltaTrafficHandler.post(deltaTrafficTick)
        }
    }
""" + notice[end:]
notice = replace_exact(notice, "        // Reset last query time to avoid querying stats too soon after showing the notification\n        lastQueryTime = System.currentTimeMillis()\n\n", "")
notice = replace_exact(notice, "    fun cancelNotification() {\n        val service = getService() ?: return", "    fun cancelNotification() {\n        stopSpeedNotification()\n        val service = getService() ?: return")
notice = replace_exact(notice, "        speedNotificationJob?.cancel()\n        speedNotificationJob = null\n", "")
start = notice.index("    fun stopSpeedNotification() {")
end = notice.index("\n    /**", start)
notice = notice[:start] + """    fun stopSpeedNotification() {
        deltaTrafficHandler.post {
            deltaSampling = false
            deltaSampleGeneration++
            deltaTrafficHandler.removeCallbacks(deltaTrafficTick)
            deltaTrafficWindow.reset()
            deltaSendTraffic(android.os.SystemClock.elapsedRealtime(), 0L, 0L)
            val generation=deltaSampleGeneration
            deltaNoticeHandler.post {
                if(generation==deltaSampleGeneration && !deltaSampling && MmkvManager.decodeSettingsBool(AppConfig.PREF_SPEED_ENABLED)==true)
                    updateNotification("", 0L, 0L)
            }
        }
    }
""" + notice[end:]
start = notice.index("    private fun updateSpeedNotificationOnce(")
end = notice.index("\n    /**", start)
notice = notice[:start] + """    private fun deltaSendTraffic(now: Long, down: Long, up: Long) {
        val service = getService() ?: return
        service.sendBroadcast(Intent(AppConfig.BROADCAST_ACTION_ACTIVITY).apply {
            setPackage(service.packageName)
            putExtra("key", com.v2ray.ang.delta.DeltaTraffic.MESSAGE)
            putExtra(com.v2ray.ang.delta.DeltaTraffic.EXTRA, longArrayOf(now, down, up))
        })
    }

    private fun deltaReadTraffic() {
        val epoch = CoreServiceManager.deltaTrafficGeneration()
        val stats = if (epoch >= 0L) CoreServiceManager.queryAllOutboundTrafficStats() else emptyList()
        val now = android.os.SystemClock.elapsedRealtime()
        val unchanged = epoch >= 0L && epoch == CoreServiceManager.deltaTrafficGeneration()
        val elapsed = deltaTrafficWindow.interval(now, if (unchanged) epoch else -1L)
        if (!unchanged || elapsed == null) {
            deltaSendTraffic(now, 0L, 0L)
            return
        }
        val traffic = com.v2ray.ang.delta.DeltaTraffic
        var proxyUp = 0L
        var proxyDown = 0L
        var directUp = 0L
        var directDown = 0L
        for (stat in stats) {
            when (stat.tag) {
                AppConfig.TAG_BLOCKED -> Unit
                AppConfig.TAG_DIRECT -> when (stat.direction) {
                    AppConfig.UPLINK -> directUp = traffic.add(directUp, stat.value)
                    AppConfig.DOWNLINK -> directDown = traffic.add(directDown, stat.value)
                    else -> Unit
                }
                else -> when (stat.direction) {
                    AppConfig.UPLINK -> proxyUp = traffic.add(proxyUp, stat.value)
                    AppConfig.DOWNLINK -> proxyDown = traffic.add(proxyDown, stat.value)
                    else -> Unit
                }
            }
        }
        val up = traffic.rate(proxyUp, elapsed)
        val down = traffic.rate(proxyDown, elapsed)
        // Only proxied traffic: exclude direct/bypass and blocked traffic.
        deltaSendTraffic(now, down, up)
        // Retain optional upstream notification without reading/resetting counters again.
        if (MmkvManager.decodeSettingsBool(AppConfig.PREF_SPEED_ENABLED) == true &&
            now - deltaLastNotificationAt >= 3000L) {
            val text = StringBuilder()
            appendSpeedString(text, AppConfig.TAG_PROXY, up.toDouble(), down.toDouble())
            val directUpRate = traffic.rate(directUp, elapsed)
            val directDownRate = traffic.rate(directDown, elapsed)
            appendSpeedString(text, AppConfig.TAG_DIRECT, directUpRate.toDouble(), directDownRate.toDouble())
            val generation=deltaSampleGeneration
            deltaNoticeHandler.post {
                if(deltaSampling && generation==deltaSampleGeneration && epoch==CoreServiceManager.deltaTrafficGeneration())
                    updateNotification(text.toString(), traffic.add(up, down), traffic.add(directUpRate, directDownRate))
            }
            deltaLastNotificationAt = now
        }
    }
""" + notice[end:]
notification.write_text(notice)

# Real ping: test every profile once before retrying failures, with bounded native
# concurrency and a different CDN endpoint. Preserve the upstream global CUSTOM
# lock: parallel full-config teardown can crash the JNI test process.
worker = src / "service/RealPingWorkerService.kt"
probe = worker.read_text()
probe = replace_exact(probe, "import kotlinx.coroutines.joinAll", """import kotlinx.coroutines.joinAll
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.util.concurrent.ConcurrentLinkedQueue""")
probe = replace_exact(probe, "private val concurrency = SettingsManager.getRealPingConcurrency()", "private val concurrency = SettingsManager.getRealPingConcurrency().coerceIn(1, 4)")
start = probe.index("    fun start() {")
end = probe.index("    fun cancel()", start)
probe = probe[:start] + """    fun start() {
        val targets = guids.distinct()
        totalCount.set(targets.size)
        val retry = ConcurrentLinkedQueue<String>()
        val primary = SettingsManager.getDelayTestUrl()
        val endpoints = listOf(primary, "https://cp.cloudflare.com/generate_204",
            "https://captive.apple.com/hotspot-detect.html", SettingsManager.getDelayTestUrl(true)).distinct().take(3)
        scope.launch {
            try {
                runPass(targets, primary, if (onlyTcp) null else retry)
                if (!onlyTcp) {
                    for (index in 1 until endpoints.size) {
                        ensureActive()
                        val pending = retry.toList()
                        if (pending.isEmpty()) break
                        retry.clear()
                        runPass(pending, endpoints[index], if (index < endpoints.lastIndex) retry else null)
                    }
                }
                ensureActive()
                onEvent(RealPingEvent.Finish("0"))
            } catch (_: CancellationException) {
                // A cancelled batch must not publish completion or stale results.
            } finally {
                close()
            }
        }
    }

    private suspend fun runPass(
        targets: List<String>,
        url: String,
        retry: ConcurrentLinkedQueue<String>?
    ) {
        val jobs = targets.map { guid ->
            scope.launch {
                runningCount.incrementAndGet()
                try {
                    ensureActive()
                    val value = try {
                        if (onlyTcp) startTcping(guid) else startRealPing(guid, url)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        -1L
                    }
                    ensureActive()
                    if (value < 0L && retry != null) {
                        retry.add(guid)
                    } else {
                        onEvent(RealPingEvent.Result(guid, if (value >= 0L) value else -1L))
                        totalCount.decrementAndGet()
                    }
                } finally {
                    val left = runningCount.decrementAndGet()
                    if (scope.isActive) {
                        onEvent(RealPingEvent.Progress("$left / " + totalCount.get()))
                    }
                }
            }
        }
        joinAll(*jobs.toTypedArray())
    }

""" + probe[end:]
probe = replace_exact(probe, "private suspend fun startRealPing(guid: String): Long", "private suspend fun startRealPing(guid: String, url: String): Long")
start = probe.index("        if (!config.configType.isComplexType()", probe.index("private suspend fun startRealPing"))
end = probe.index("        val configResult", start)
probe = probe[:start] + probe[end:]
probe = replace_exact(probe, "            CoreNativeManager.measureOutboundDelay(configResult.content, SettingsManager.getDelayTestUrl())", "            CoreNativeManager.measureOutboundDelay(deltaProbeConfig(configResult.content, config.configType), url)")
probe = replace_exact(probe, "        return RealPingExecutionLimiter.run(config.configType) {", """        currentCoroutineContext().ensureActive()
        return RealPingExecutionLimiter.run(config.configType) {""")
# Standalone native probes discard routing/DNS. For an unambiguous custom
# config whose first outbound is direct/block, select its single real proxy
# outbound instead of accidentally measuring the physical internet.
probe = replace_exact(probe, "    private fun startTcping(guid: String): Long {", """    private fun deltaProbeConfig(raw:String,type:EConfigType):String {
        if(type!=EConfigType.CUSTOM)return raw
        val root=com.google.gson.JsonParser.parseString(raw).asJsonObject
        val out=root.getAsJsonArray("outbounds") ?: error("No outbounds")
        val remote=setOf("vless","vmess","trojan","shadowsocks","socks","http","wireguard","hysteria2","hysteria")
        val candidates=out.mapNotNull{it.takeIf{v->v.isJsonObject}?.asJsonObject}
            .filter{it.get("protocol")?.asString in remote}
        if(out.size()>0&&out[0].isJsonObject&&out[0].asJsonObject.get("protocol")?.asString in remote)return raw
        val target=candidates.singleOrNull() ?: error("No unambiguous proxy for standalone test")
        val ordered=com.google.gson.JsonArray().apply{
            add(target)
            out.forEach{if(it!==target)add(it)}
        }
        root.add("outbounds",ordered)
        return root.toString()
    }

    private fun startTcping(guid: String): Long {""")
worker.write_text(probe)
# Connected ping already uses the running core. Do not add a separate IP lookup.
state_code = service_manager.read_text()
# The daemon owns the actual connected time, independent of UI lifecycle.
state_code = replace_exact(state_code, "    private var isReloading = false", """    private var isReloading = false
    @Volatile private var deltaConnectedSince = 0L
    @Volatile private var deltaRunningGuid = ""
    @Volatile private var deltaLastVerified=0L
    private fun deltaRunningState() = "$deltaConnectedSince|$deltaRunningGuid"

    // A real HTTPS request through the local SOCKS inbound used by HEV, with
    // normal TLS verification and no direct-network fallback.
    private val deltaSocksClient by lazy {
        okhttp3.OkHttpClient.Builder()
            .proxy(java.net.Proxy(java.net.Proxy.Type.SOCKS,
                java.net.InetSocketAddress("127.0.0.1",SettingsManager.getSocksPort())))
            .connectTimeout(6,java.util.concurrent.TimeUnit.SECONDS)
            .readTimeout(6,java.util.concurrent.TimeUnit.SECONDS)
            .callTimeout(8,java.util.concurrent.TimeUnit.SECONDS)
            .followRedirects(false).followSslRedirects(false)
            .retryOnConnectionFailure(false)
            .connectionPool(okhttp3.ConnectionPool(0,1,java.util.concurrent.TimeUnit.SECONDS))
            .build()
    }
    private fun deltaMeasureRunning(url:String):Long {
        val guid=deltaRunningGuid
        val since=deltaConnectedSince
        val value=if(!SettingsManager.isUsingHevTun()||!SettingsManager.getSocksUsername().isNullOrEmpty()){
            coreController.measureDelay(url)
        }else{
            val start=android.os.SystemClock.elapsedRealtime()
            val request=okhttp3.Request.Builder().url(url).header("Connection","close").get().build()
            deltaSocksClient.newCall(request).execute().use{response->
                if(response.code==200||response.code==204)
                    android.os.SystemClock.elapsedRealtime()-start else -1L
            }
        }
        if(value>=0L&&!isReloading&&guid==deltaRunningGuid&&since==deltaConnectedSince)
            deltaLastVerified=android.os.SystemClock.elapsedRealtime()
        return value
    }
""")
state_code = replace_exact(state_code, '        if (!isReload) {\n            MessageHelper.sendMsg2UI(service, AppConfig.MSG_STATE_START_SUCCESS, "")\n        }', """        val previousGuid = deltaRunningGuid
        deltaRunningGuid = guid
        deltaLastVerified=0L
        if (!isReload) {
            deltaConnectedSince = android.os.SystemClock.elapsedRealtime()
            MessageHelper.sendMsg2UI(service, AppConfig.MSG_STATE_START_SUCCESS, deltaRunningState())
        } else if (previousGuid != guid) {
            MessageHelper.sendMsg2UI(service, AppConfig.MSG_STATE_RUNNING, deltaRunningState())
        }""")
state_code = replace_exact(state_code, 'MessageHelper.sendMsg2UI(serviceControl.getService(), AppConfig.MSG_STATE_RUNNING, "")', 'MessageHelper.sendMsg2UI(serviceControl.getService(), AppConfig.MSG_STATE_RUNNING, deltaRunningState())')
state_code = replace_exact(state_code, "    fun stopCoreLoop(): Boolean {", "    fun stopCoreLoop(): Boolean {\n        deltaConnectedSince = 0L\n        deltaRunningGuid = \"\"")
state_code = replace_exact(state_code, "            val endpoint = if (time >= 0) SpeedtestManager.getRemoteIPInfo() else null\n", "")
state_code = replace_exact(state_code, "                country = endpoint?.country,\n                ipAddress = endpoint?.ipAddress,\n", "")
# Use independent HTTPS destinations on the already-running core, not a TCP
# measurement or a test of another server. Reject a result after a GUID change.
start = state_code.index("            var time = -1L", state_code.index("private fun measureV2rayDelay"))
end = state_code.index("            val result = ConnectionTestResult(", start)
state_code = state_code[:start] + """            val testedGuid = deltaRunningGuid
            val testedSince = deltaConnectedSince
            var time = -1L
            var errorStr = ""
            val endpoints = listOf(SettingsManager.getDelayTestUrl(),
                "https://cp.cloudflare.com/generate_204",
                "https://captive.apple.com/hotspot-detect.html",
                SettingsManager.getDelayTestUrl(true)).distinct().take(3)
            for (url in endpoints) {
                ensureActive()
                if (isReloading || testedGuid != deltaRunningGuid || testedSince != deltaConnectedSince) break
                time = try {
                    deltaMeasureRunning(url)
                } catch (_: Exception) {
                    -1L
                }
                if (time >= 0L) break
            }
            ensureActive()
            if (isReloading || testedGuid != deltaRunningGuid || testedSince != deltaConnectedSince) time = -1L
""" + state_code[end:]
state_code = replace_exact(state_code, "                if (isRunning()) {\n                    MessageHelper.sendMsg2UI(service, AppConfig.MSG_MEASURE_DELAY_RESULT", "                if (isRunning() && !isReloading && testedGuid == deltaRunningGuid && testedSince == deltaConnectedSince) {\n                    MessageHelper.sendMsg2UI(service, AppConfig.MSG_MEASURE_DELAY_RESULT")
# A temporary in-place core reload is not a disconnected VPN service.
state_code = replace_exact(state_code, "                    if (isRunning()) {\n                        NotificationManager.startSpeedNotification()", "                    if (isRunning() || isReloading) {\n                        if(!isReloading)NotificationManager.startSpeedNotification()")
# Serialize reloads from network handover, health repair and explicit refresh.
state_code = replace_exact(state_code, "    private fun reloadCore(): Boolean {", "    @Synchronized private fun reloadCore(): Boolean {")
service_manager.write_text(state_code)

monitor=src/"service/NetworkMonitor.kt"
monitor_code=monitor.read_text()
monitor_code=replace_exact(monitor_code,"const val HANDOVER_DEBOUNCE_MS = 1000L","const val HANDOVER_DEBOUNCE_MS = 2500L")
monitor_code=replace_exact(monitor_code,"            // it's a good idea to refresh capabilities\n            onUnderlyingNetworksChanged(arrayOf(network))","            if(network==upstream)onUnderlyingNetworksChanged(arrayOf(network))")
monitor_code=replace_exact(monitor_code,"            onUnderlyingNetworksChanged(null)","            if(network==upstream)onUnderlyingNetworksChanged(null)")
monitor_code=replace_exact(monitor_code,"                onHandover()","                if(registered&&upstream==network)onHandover()")
monitor.write_text(monitor_code)

# Bind each VPN start to the validated monotonic deadline, including in the daemon process.
launcher = src / "core/LauncherManager.kt"
launch_code = launcher.read_text()
for old, new in [
    ("fun startServiceFromToggle(context: Context): Boolean", "fun startServiceFromToggle(context: Context, deltaDeadline: Long = 0L, deltaToken: String = \"\"): Boolean"),
    ("startContextService(context)", "startContextService(context, deltaDeadline, deltaToken)"),
    ("private fun startContextService(context: Context)", "private fun startContextService(context: Context, deltaDeadline: Long = 0L, deltaToken: String = \"\")"),
    ("ContextCompat.startForegroundService(context, intent)", 'ContextCompat.startForegroundService(context, intent.putExtra("deltaDeadline", deltaDeadline).putExtra("deltaToken", deltaToken))'),
]:
    assert old in launch_code, old
    launch_code = launch_code.replace(old,new,1)
launcher.write_text(launch_code)
vpn = src / "service/CoreVpnService.kt"
vpn_code = vpn.read_text()
for old,new in [
    ("private var isRunning = false", """private var isRunning = false
    private val deltaHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private var deltaDeadline = 0L
    private var deltaToken = ""
    private var deltaGeneration = 0L
    private val deltaExecutor = java.util.concurrent.Executors.newSingleThreadExecutor()
    private val deltaApi = com.v2ray.ang.delta.DeltaAccountApi()
    private val deltaRefreshCheck = object : Runnable {
        override fun run() {
            if (!isRunning || deltaToken.isEmpty()) return
            val generation=deltaGeneration
            val token=deltaToken
            deltaExecutor.execute {
                val result=runCatching {
                    val status=deltaApi.status(token)
                    val cursor=com.v2ray.ang.delta.DeltaRefreshCursor(token)
                    if(status.canConnect && cursor.due(status)) deltaApi.session(token) else status
                }
                deltaHandler.post {
                    if(!isRunning||generation!=deltaGeneration)return@post
                    result.onSuccess { a ->
                        if(!a.canConnect || a.remainingSeconds()<=0){stopAllService();return@onSuccess}
                        // Renewed accounts may extend the already-running session deadline.
                        deltaDeadline=a.deadlineElapsed
                        val cursor=com.v2ray.ang.delta.DeltaRefreshCursor(token)
                        if(a.configsReady && a.configs.isNotEmpty() && cursor.due(a)){
                            runCatching {
                                val repo=com.v2ray.ang.delta.DeltaSubscriptions(this@CoreVpnService)
                                repo.refresh(a.configs,true)
                                val restart=cursor.reconnect(a)
                                if(restart){
                                    repo.activateLatest()
                                    if(!CoreServiceManager.reloadDeltaSubscription()){stopAllService();return@onSuccess}
                                }
                                cursor.applied(a,restart)
                            }
                        }
                    }.onFailure {
                        if(it is com.v2ray.ang.delta.DeltaApiException && (it.sessionRevoked || (it.status==409 && it.reason=="dedicated_required")))stopAllService()
                    }
                    if(isRunning&&generation==deltaGeneration)deltaHandler.postDelayed(this,30000L)
                }
            }
        }
    }
    private val deltaExpiryCheck = object : Runnable {
        override fun run() {
            val left = deltaDeadline - android.os.SystemClock.elapsedRealtime()
            if (left <= 0L) stopAllService() else deltaHandler.postDelayed(this, minOf(1000L,left))
        }
    }"""),
    ("super.onDestroy()", "if (isRunning) stopAllService()\n        deltaGeneration++\n        deltaHandler.removeCallbacksAndMessages(null)\n        deltaExecutor.shutdownNow()\n        super.onDestroy()"),
    ("NotificationManager.ensureForeground()", """NotificationManager.ensureForeground()
        val deadline = intent?.getLongExtra("deltaDeadline",0L) ?: 0L
        if (deadline <= android.os.SystemClock.elapsedRealtime()) {
            stopSelf()
            return START_NOT_STICKY
        }
        deltaDeadline = deadline
        deltaToken = intent?.getStringExtra("deltaToken").orEmpty()
        if (!deltaToken.matches(Regex("[a-f0-9]{64}"))) {
            stopSelf()
            return START_NOT_STICKY
        }
        deltaGeneration++"""),
    ("        startService()\n        return START_STICKY", "        startService()\n        deltaHandler.removeCallbacksAndMessages(null)\n        deltaHandler.post(deltaExpiryCheck)\n        deltaHandler.postDelayed(deltaRefreshCheck,30000L)\n        return START_NOT_STICKY"),
    ("private fun stopAllService(isForced: Boolean = true) {", "private fun stopAllService(isForced: Boolean = true) {\n        deltaGeneration++\n        deltaHandler.removeCallbacksAndMessages(null)"),
]:
    assert old in vpn_code, old
    vpn_code=vpn_code.replace(old,new,1)
# Android owns lockdown enforcement, including while the process is dead.
# Recover system starts using a fresh authenticated session, never an expired cached deadline.
boot_start = vpn_code.index("    override fun onStartCommand(")
boot_end = vpn_code.index("    override fun getService()",boot_start)
vpn_code = vpn_code[:boot_start] + """    private val deltaSecurity get()=com.v2ray.ang.delta.DeltaSecurity
    private var deltaBooting=false
    private var deltaProbeFailures=0
    private var deltaLastRepair=0L

    fun reportDeltaSecurity(){
        if(android.os.Build.VERSION.SDK_INT>=29){
            com.v2ray.ang.helper.MessageHelper.sendMsg2UI(this,deltaSecurity.MESSAGE,
                (if(isAlwaysOn) "1" else "0")+(if(isLockdownEnabled) "1" else "0"))
        }
    }

    override fun onStartCommand(intent:Intent?,flags:Int,startId:Int):Int{
        NotificationManager.ensureForeground()
        reportDeltaSecurity()
        val tileStart=intent?.action==deltaSecurity.TILE_CONNECT
        if(isRunning){
            if(tileStart)deltaSecurity.markRecovering(false)
            return START_NOT_STICKY
        }
        val systemStart=intent==null||intent.action==SERVICE_INTERFACE||tileStart
        if(tileStart){
            // Only our non-exported VPN service accepts this action; never trust a
            // cached deadline or skip the fresh authenticated recovery flow.
            if(android.net.VpnService.prepare(this)!=null||deltaSecurity.paused()){
                deltaSecurity.markRecovering(false);stopSelf();return START_NOT_STICKY
            }
            MmkvManager.encodeSettings(AppConfig.PREF_MODE,AppConfig.VPN)
            SettingsManager.refreshRuntimeSocksPort()
        }
        val deadline=intent?.getLongExtra("deltaDeadline",0L)?:0L
        val token=intent?.getStringExtra("deltaToken").orEmpty()
        if(!systemStart&&deadline>android.os.SystemClock.elapsedRealtime()&&token.matches(Regex("[a-f0-9]{64}"))){
            if(deltaBooting){deltaGeneration++;deltaApi.cancelPending();deltaBooting=false;deltaSecurity.markRecovering(false)}
            if(deltaSecurity.paused()){stopSelf();return START_NOT_STICKY}
            beginDeltaTunnel(deadline,token)
            return START_NOT_STICKY
        }
        if(!systemStart||deltaSecurity.paused()){stopSelf();return START_NOT_STICKY}
        if(deltaBooting)return START_NOT_STICKY
        deltaBooting=true
        val generation=++deltaGeneration
        recoverDeltaSession(generation,0)
        return START_NOT_STICKY
    }
    private fun recoverDeltaSession(generation:Long,tries:Int){
        if(generation!=deltaGeneration||deltaSecurity.paused()){deltaBooting=false;deltaSecurity.markRecovering(false);stopSelf();return}
        deltaSecurity.markRecovering(true)
        deltaExecutor.execute{
            val result=runCatching{
                val token=com.v2ray.ang.delta.DeltaSessionStore(this).read()?:throw IllegalStateException("delta_missing_session")
                SettingsManager.initAssets(this,assets)
                deltaApi.session(token)
            }
            deltaHandler.post{
                if(generation!=deltaGeneration)return@post
                if(deltaSecurity.paused()){deltaBooting=false;deltaSecurity.markRecovering(false);stopSelf();return@post}
                val a=result.getOrNull()
                if(a!=null&&(!a.canConnect||a.remainingSeconds()<=0)){
                    deltaSecurity.pause(true);deltaBooting=false;stopSelf();return@post
                }
                if(result.exceptionOrNull()?.message=="delta_missing_session"){
                    deltaSecurity.pause(true);deltaBooting=false;stopSelf();return@post
                }
                val revoked=result.exceptionOrNull() as? com.v2ray.ang.delta.DeltaApiException
                if(revoked?.sessionRevoked==true||(revoked?.status==409&&revoked.reason=="dedicated_required")){
                    deltaSecurity.pause(true);deltaBooting=false;stopSelf();return@post
                }
                val imported=a!=null&&a.configsReady&&a.configs.isNotEmpty()&&runCatching{
                    val repo=com.v2ray.ang.delta.DeltaSubscriptions(this)
                    repo.refresh(a.configs);repo.activateLatest()
                    check(repo.canConnect())
                    com.v2ray.ang.delta.DeltaRefreshCursor(a.token).applied(a,true)
                    true
                }.getOrDefault(false)
                if(imported&&a!=null&&!deltaSecurity.paused()){
                    deltaBooting=false;deltaSecurity.markRecovering(false)
                    beginDeltaTunnel(a.deadlineElapsed,a.token)
                }else if(tries<3){
                    deltaSecurity.markRecovering(true)
                    deltaHandler.postDelayed({recoverDeltaSession(generation,tries+1)},minOf(30000L,3000L*(1L shl tries)))
                }else{
                    deltaBooting=false;deltaSecurity.markRecovering(false);stopSelf()
                }
            }
        }
    }
    private fun beginDeltaTunnel(deadline:Long,token:String){
        if(deadline<=android.os.SystemClock.elapsedRealtime()||deltaSecurity.paused()){stopSelf();return}
        if(!tryLockStart())return
        deltaDeadline=deadline;deltaToken=token;deltaGeneration++
        deltaProbeFailures=0;deltaLastRepair=0L
        if(!setupVpnService()){
            unlockStart();stopSelf();return
        }
        startService()
        if(isRunning){
            deltaHandler.removeCallbacksAndMessages(null)
            deltaHandler.post(deltaExpiryCheck)
            deltaHandler.postDelayed(deltaRefreshCheck,30000L)
        }
        reportDeltaSecurity()
    }

""" + vpn_code[boot_end:]
vpn_code=replace_exact(vpn_code,"        if (isRunning) stopAllService()\n        deltaGeneration++","        deltaSecurity.markRecovering(false)\n        deltaApi.cancelPending()\n        if (isRunning) stopAllService()\n        deltaGeneration++")
vpn_code=replace_exact(vpn_code,"        deltaGeneration++\n        deltaHandler.removeCallbacksAndMessages(null)\n//", "        deltaGeneration++\n        deltaHandler.removeCallbacksAndMessages(null)\n        deltaSecurity.markRecovering(false)\n//")
# Full routing for Android lockdown: no per-app exceptions except the VPN application's own transport.
vpn_code=replace_exact(vpn_code,"val bypassLan = SettingsManager.routingRulesetsBypassLan()","val bypassLan = SettingsManager.routingRulesetsBypassLan() && !(android.os.Build.VERSION.SDK_INT>=29 && isLockdownEnabled)")
vpn_code=replace_exact(vpn_code,"if (MmkvManager.decodeSettingsBool(AppConfig.PREF_IPV6_ENABLED) == true) {","if (MmkvManager.decodeSettingsBool(AppConfig.PREF_IPV6_ENABLED) == true || (android.os.Build.VERSION.SDK_INT>=29 && isLockdownEnabled)) {")
vpn_code=replace_exact(vpn_code,"        val selfPackageName = BuildConfig.APPLICATION_ID","        val selfPackageName = BuildConfig.APPLICATION_ID\n        if(android.os.Build.VERSION.SDK_INT>=29 && isLockdownEnabled){builder.addDisallowedApplication(selfPackageName);return}")
# Health check is optional, uses the running core and only repairs after a fresh valid status.
vpn_code=replace_exact(vpn_code,"                deltaHandler.post {\n                    if(!isRunning||generation!=deltaGeneration)return@post","""                val healthy=if(deltaSecurity.autoRecovery()&&result.getOrNull()?.canConnect==true)
                    CoreServiceManager.deltaHealthProbe() else null
                deltaHandler.post {
                    if(!isRunning||generation!=deltaGeneration)return@post
                    reportDeltaSecurity()
                    if(healthy==true||!deltaSecurity.autoRecovery())deltaProbeFailures=0
                    else if(healthy==false)deltaProbeFailures++
""")
vpn_code=replace_exact(vpn_code,"                        deltaDeadline=a.deadlineElapsed","""                        deltaDeadline=a.deadlineElapsed
                        val now=android.os.SystemClock.elapsedRealtime()
                        if(deltaProbeFailures>=3&&deltaSecurity.autoRecovery()&&!deltaSecurity.paused()&&(deltaLastRepair==0L||now-deltaLastRepair>=120000L)){
                            deltaProbeFailures=0;deltaLastRepair=now
                            if(!CoreServiceManager.reloadDeltaSubscription()&&!CoreServiceManager.isRunning()){stopAllService();return@onSuccess}
                        }""")
# Stop rather than endlessly auto-reconnect an exhausted or explicitly revoked subscription.
vpn_code=replace_exact(vpn_code,"if(!a.canConnect || a.remainingSeconds()<=0){stopAllService();return@onSuccess}","if(!a.canConnect || a.remainingSeconds()<=0){deltaSecurity.pause(true);stopAllService();return@onSuccess}")
vpn_code=replace_exact(vpn_code,'if(it is com.v2ray.ang.delta.DeltaApiException && (it.sessionRevoked || (it.status==409 && it.reason=="dedicated_required")))stopAllService()','if(it is com.v2ray.ang.delta.DeltaApiException && (it.sessionRevoked || (it.status==409 && it.reason=="dedicated_required"))){deltaSecurity.pause(true);stopAllService()}')
vpn_code=replace_exact(vpn_code,"if (left <= 0L) stopAllService() else","if (left <= 0L) {deltaSecurity.pause(true);stopAllService()} else")
vpn.write_text(vpn_code)
state_code=service_manager.read_text()
state_code=replace_exact(state_code,"                AppConfig.MSG_REGISTER_CLIENT -> {","""                com.v2ray.ang.delta.DeltaSecurity.TILE_QUERY -> {
                    if (isOrderedBroadcast) resultCode = Activity.RESULT_OK
                    MessageHelper.sendMsg2UI(serviceControl.getService(),com.v2ray.ang.delta.DeltaSecurity.TILE_STATE,
                        if(isRunning()) "1" else "0", intent?.getStringExtra("content"))
                }
                com.v2ray.ang.delta.DeltaSecurity.QUERY -> {
                    if (isOrderedBroadcast) resultCode = Activity.RESULT_OK
                    (serviceControl.getService() as? com.v2ray.ang.service.CoreVpnService)?.reportDeltaSecurity()
                }
                AppConfig.MSG_REGISTER_CLIENT -> {""")
state_code=replace_exact(state_code,"    fun reloadDeltaSubscription(): Boolean = reloadCore()","""    fun reloadDeltaSubscription(): Boolean = reloadCore()
    fun deltaHealthProbe():Boolean?{
        if(isReloading)return null
        if(!isRunning())return false
        if(deltaLastVerified>0L&&android.os.SystemClock.elapsedRealtime()-deltaLastVerified<30000L)return true
        val first=runCatching{deltaMeasureRunning(SettingsManager.getDelayTestUrl())}.getOrDefault(-1L)
        if(first>=0L)return true
        if(isReloading)return null
        return runCatching{deltaMeasureRunning("https://cp.cloudflare.com/generate_204")>=0L}.getOrDefault(false)
    }""")
service_manager.write_text(state_code)



gradle = app / "build.gradle.kts"
s = gradle.read_text()
for old, new in [
    ('applicationId = "com.v2ray.ang"', 'applicationId = "com.delta.vpn"'),
    ('versionCode = 755', 'versionCode = 40'),
    ('versionName = "2.3.15"', 'versionName = "1.9.3"'),
    ('applicationIdSuffix = ".fdroid"', ''),
]:
    assert old in s, old
    s = s.replace(old, new, 1)
gradle.write_text(s)

# Only the dedicated Delta screen is reachable; no generic imports, edits, backup, widgets or Tasker.
manifest = app / "src/main/AndroidManifest.xml"
a = "{http://schemas.android.com/apk/res/android}"
ET.register_namespace("android", a[1:-1])
ET.register_namespace("tools", "http://schemas.android.com/tools")
tree = ET.parse(manifest)
application = tree.getroot().find("application")
assert application is not None
application.set(a+"allowBackup", "false")
application.set(a+"label", "Delta VPN")
application.set(a+"icon", "@drawable/delta_icon")
application.set(a+"roundIcon", "@drawable/delta_icon")
for node in list(application):
    name = node.get(a+"name", "")
    if node.tag == "activity":
        if name != ".ui.main.MainActivity":
            application.remove(node)
        else:
            node.set(a+"label", "Delta VPN")
            node.set(a+"exported", "true")
            for child in list(node):
                if child.tag in ("intent-filter", "meta-data"):
                    node.remove(child)
            f = ET.SubElement(node,"intent-filter")
            ET.SubElement(f,"action",{a+"name":"android.intent.action.MAIN"})
            ET.SubElement(f,"category",{a+"name":"android.intent.category.LAUNCHER"})
            f = ET.SubElement(node,"intent-filter")
            ET.SubElement(f,"action",{a+"name":"android.service.quicksettings.action.QS_TILE_PREFERENCES"})
            ET.SubElement(f,"category",{a+"name":"android.intent.category.DEFAULT"})
    elif node.tag in ("activity-alias", "receiver"):
        application.remove(node)
    elif node.tag == "service" and name == ".service.QSTileService":
        node.set(a+"label", "DELTA VPN")
        node.set(a+"icon", "@drawable/delta_stat")
        node.set(a+"exported", "true")
        node.set(a+"permission", "android.permission.BIND_QUICK_SETTINGS_TILE")
        node.attrib.pop(a+"process", None)
        node.attrib.pop(a+"foregroundServiceType", None)
        for child in list(node):
            if child.tag in ("property", "meta-data"):
                node.remove(child)
        ET.SubElement(node,"meta-data",{a+"name":"android.service.quicksettings.TOGGLEABLE_TILE",a+"value":"true"})
    elif node.tag == "service" and name in (".service.CoreRootService", ".service.CoreProxyOnlyService"):
        application.remove(node)
    elif node.tag == "service" and name == ".service.CoreVpnService":
        # Android VPN settings may use the service label rather than the app label.
        node.set(a+"label", "Delta VPN")
        node.set(a+"icon", "@drawable/delta_icon")
        for child in node.findall("meta-data"):
            if child.get(a+"name") == "android.net.VpnService.SUPPORTS_ALWAYS_ON":
                child.set(a+"value","true")
assert any(n.get(a+"name")==".ui.main.MainActivity" for n in application)
assert any(n.get(a+"name")==".service.QSTileService" and n.get(a+"permission")=="android.permission.BIND_QUICK_SETTINGS_TILE" for n in application)
tree.write(manifest, encoding="utf-8", xml_declaration=True)

# The account API must use the system CA store, even though the upstream VPN
# application permits user-installed CAs for other networking features.
network_config = app / "src/main/res/xml/network_security_config.xml"
network_tree = ET.parse(network_config)
network_root = network_tree.getroot()
assert network_root.tag == "network-security-config"
api_config = ET.SubElement(network_root, "domain-config", {"cleartextTrafficPermitted": "false"})
ET.SubElement(api_config, "domain", {"includeSubdomains": "false"}).text = urlsplit(endpoint).hostname
anchors = ET.SubElement(api_config, "trust-anchors")
ET.SubElement(anchors, "certificates", {"src": "system"})
network_tree.write(network_config, encoding="utf-8", xml_declaration=True)

# Keep credentials out of Android cloud/device-transfer backups.
# Flavor-specific resources (notably fdroid) override the main app_name.
for node in (app / "src").glob("*/res/values*/*.xml"):
    value = node.read_text()
    value = re.sub(r'(<string name="app_name"[^>]*>).*?(</string>)', r'\g<1>Delta VPN\g<2>', value)
    node.write_text(value)
icon = app / "src/main/res/drawable/delta_icon.xml"
icon.write_text((overlay / "delta_icon.xml").read_text())
(icon.parent / "delta_power.xml").write_text((overlay / "delta_power.xml").read_text())
(icon.parent / "delta_stat.xml").write_text((overlay / "delta_stat.xml").read_text())
print("Delta overlay applied.")
