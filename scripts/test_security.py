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
assert 'deltaProbeFailures>=2' in prep and 'now-deltaLastRepair>=120000L' in prep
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
