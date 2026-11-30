package com.v2ray.ang.delta

import android.content.Context
import android.os.SystemClock
import android.provider.Settings
import com.v2ray.ang.handler.MmkvManager

/** System lockdown, not an app-owned switch: never report a local preference as protection. */
object DeltaSecurity {
    const val MESSAGE=90471
    const val QUERY=90472
    const val TILE_QUERY=90473
    const val TILE_STATE=90474
    const val TILE_CONNECT="com.delta.vpn.action.TILE_CONNECT"
    private const val AUTO="delta_security_auto_recovery_v1"
    private const val PAUSED="delta_security_manual_pause_v1"
    private const val RECOVERY="delta_security_recovery_elapsed_v1"
    fun autoRecovery()=MmkvManager.decodeSettingsBool(AUTO,false)
    fun setAutoRecovery(value:Boolean){MmkvManager.encodeSettings(AUTO,value)}
    fun paused()=MmkvManager.decodeSettingsBool(PAUSED,false)
    fun pause(value:Boolean){MmkvManager.encodeSettings(PAUSED,value);if(value)markRecovering(false)}
    fun markRecovering(value:Boolean){MmkvManager.encodeSettings(RECOVERY,if(value)SystemClock.elapsedRealtime().toString() else "")}
    fun recovering():Boolean{
        val stamp=MmkvManager.decodeSettingsString(RECOVERY)?.toLongOrNull()?:return false
        val age=SystemClock.elapsedRealtime()-stamp
        return age in 0L..90000L&&!paused()
    }
    /** Some OEMs restrict these reads; null means unknown, not disabled. */
    fun lockdownSetting(context:Context):Boolean?=runCatching{
        val owner=Settings.Secure.getString(context.contentResolver,"always_on_vpn_app")?:return@runCatching null
        if(owner!=context.packageName)return@runCatching false
        val value=Settings.Secure.getString(context.contentResolver,"always_on_vpn_lockdown")?:return@runCatching null
        when(value){"1"->true;"0"->false;else->null}
    }.getOrNull()
}