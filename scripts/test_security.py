"""Structural regression checks; Android behavior still needs physical-device tests."""
from pathlib import Path
import ast
root=Path(__file__).resolve().parents[1]
prep=(root/"scripts/prepare.py").read_text()
ast.parse(prep)
ui=(root/"delta/MainActivity.kt").read_text()
sec=(root/"delta/DeltaSecurity.kt").read_text()
assert 'child.set(a+"value","true")' in prep
assert 'android.net.VpnService.SUPPORTS_ALWAYS_ON' in prep
assert 'deltaApi.session(token)' in prep and 'DeltaSessionStore(this).read()' in prep
assert 'beginDeltaTunnel(a.deadlineElapsed,a.token)' in prep
assert 'deltaSecurity.paused()' in prep and 'deltaSecurity.pause(true)' in prep
assert 'deltaProbeFailures>=3' in prep and 'now-deltaLastRepair>=120000L' in prep
assert 'isLockdownEnabled' in prep and 'isAlwaysOn' in prep
assert 'Settings.ACTION_VPN_SETTINGS' in ui
assert 'decodeSettingsBool(AUTO,false)' in sec
assert 'security.pause(false)' in ui and 'security.pause(true)' in ui
assert 'delta_security_recovery_elapsed_v1' in sec
assert 'isLockdownEnabled' not in sec or 'lockdownSetting' in sec
assert 'actionButton' not in ui and 'private lateinit var steps:TextView' not in ui
print("DELTA_SECURITY_SOURCE_CONTRACTS_OK")

assert 'node.set(a+"label", "Delta VPN")' in prep
assert 'glob("*/res/values*/*.xml")' in prep
assert 'startupVpnHelp.visibility=if(starting&&restoreRetryAt>0L&&systemLock!=false)' in ui
assert 'trackTintList=ColorStateList' in ui
print("DELTA_SECURITY_UI_CONTRACTS_OK")

assert 'const val QUERY=90472' in sec
assert 'DeltaSecurity.QUERY ->' in prep
assert 'daemonLockdown=flags[0]==' in ui
assert 'class DeltaShieldView' in ui and 'age in 0L..8000L' in ui
print("DELTA_SECURITY_LIVE_INDICATOR_CONTRACTS_OK")


tile=(root/"delta/DeltaTileService.kt").read_text()
assert 'android.permission.BIND_QUICK_SETTINGS_TILE' in prep
assert 'node.set(a+"icon", "@drawable/delta_stat")' in prep
assert 'systemStart=intent==null||intent.action==SERVICE_INTERFACE||tileStart' in prep
assert 'android.net.VpnService.prepare(this)!=null||deltaSecurity.paused()' in prep
assert 'recoverDeltaSession(generation,0)' in prep
assert 'DeltaSecurity.TILE_CONNECT' in tile and 'startServiceFromToggle' not in tile
assert 'DeltaSessionStore(this).read()==null' in tile
assert 'DeltaSecurity.pause(true)' in tile and 'LauncherManager.stopService(this)' in tile
assert 'TILE_QUERY' in prep and 'TILE_STATE' in tile
assert 'tileActivity=java.lang.ref.WeakReference(this)' in ui
assert 'validateAccount(true)' in ui
print("DELTA_QUICK_TILE_SOURCE_CONTRACTS_OK")

# Ping batches: every distinct GUID is tried before retrying failed native probes.
assert 'runPass(targets, primary, if (onlyTcp) null else retry)' in prep
assert 'runPass(pending, endpoints[index], if (index < endpoints.lastIndex) retry else null)' in prep
assert 'https://cp.cloudflare.com/generate_204' in prep
assert 'getRealPingConcurrency().coerceIn(1, 4)' in prep
assert 'currentCoroutineContext().ensureActive()' in prep
assert 'pingTargets.all{it in delays}' in ui
assert 'MSG_MEASURE_CONFIG_NOTIFY ->' in ui
assert 'pingProgressAt < pingIdleLimitMs' in ui
assert 'watchPingBatch(id)' in ui
assert 'tr("تست ناموفق","Test failed")' in ui
assert 'tr("ناتمام","Incomplete")' in ui
print("DELTA_PING_BATCH_SOURCE_CONTRACTS_OK")

# Active-server latency: authenticated catalog validation keeps same-GUID results;
# active probes are independent of batch/usage polling and bind to daemon identity.
assert 'prunePingHistory()\n                if(wantQuick)' in ui
assert 'profile.duplicateIdentity()' in ui
assert 'MmkvManager.decodeServerRaw(guid)' in ui
assert 'oldFingerprints[guid]==key' in ui
assert 'byIdentity[key]?.singleOrNull()?.value' in ui
assert 'if (value < 0L && retry != null)' in prep
assert 'if (time >= 0L) break' in prep
assert 'private var activePingRequest: String?' in ui
assert 'if(activePingRequest!=id)return' in ui
assert 'guid!=runningGuid' in ui
assert 'if(newsForeground&&running){updateActivePingLabel();maybeTestActivePing()}' in ui
assert 'activeLiveDelay=value' in ui
assert 'catalogPingExpiresAt=SystemClock.elapsedRealtime()+15000L' in ui
assert 'if(catalogPingExpiresAt>0L&&now>=catalogPingExpiresAt' in ui
assert 'clearPingHistory();pingTargets=emptySet()' in ui
assert 'if(value>=0L)10000L else 5000L' in ui
assert 'activePingMeasuredAt=SystemClock.elapsedRealtime()' in ui
assert 'deltaNormalizeLocalSocks(result.content' in prep
assert 'java.net.Proxy.Type.SOCKS' in prep
assert 'followRedirects(false).followSslRedirects(false)' in prep
assert 'deltaMeasureRunning(url)' in prep
assert 'deltaProbeConfig(configResult.content' in prep
assert 'if (isRunning() || isReloading)' in prep
assert 'if(network==upstream)onUnderlyingNetworksChanged(null)' in prep
assert 'آخرین پینگ:' in ui
assert 'deltaRunningState()' in prep
assert 'testedGuid == deltaRunningGuid && testedSince == deltaConnectedSince' in prep
assert 'https://captive.apple.com/hotspot-detect.html' in prep
assert 'activeTunnelPing' not in ui
print("DELTA_ACTIVE_PING_SOURCE_CONTRACTS_OK")

# BroadcastReceiver's this is not an Android Context.
assert 'MessageHelper.sendMsg2TestService(this@MainActivity,TestServiceMessage(AppConfig.MSG_MEASURE_CONFIG_CANCEL))' in ui
print("DELTA_RECEIVER_CONTEXT_CONTRACT_OK")
