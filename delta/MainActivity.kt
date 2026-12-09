package com.v2ray.ang.ui.main

import android.content.BroadcastReceiver
import android.app.AlertDialog
import android.app.Dialog
import android.graphics.drawable.ColorDrawable
import com.v2ray.ang.delta.DeltaAppUpdate
import com.v2ray.ang.delta.DeltaNewsItem
import com.v2ray.ang.delta.DeltaNewsFeed
import android.animation.ValueAnimator
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import android.net.Uri
import androidx.activity.OnBackPressedCallback
import com.v2ray.ang.delta.DeltaAccountApi
import com.v2ray.ang.delta.DeltaAccount
import com.v2ray.ang.delta.DeltaApiException
import com.v2ray.ang.delta.DeltaSessionStore
import com.v2ray.ang.delta.DeltaRefreshCursor
import com.v2ray.ang.delta.DeltaTraffic
import com.v2ray.ang.delta.DeltaTrafficView
import android.os.SystemClock
import android.graphics.drawable.Drawable
import android.content.res.ColorStateList
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.v2ray.ang.dto.TestServiceMessage
import com.v2ray.ang.dto.RealPingResult
import com.v2ray.ang.dto.ConnectionTestResult
import java.util.Locale
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.VpnService
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.*
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.v2ray.ang.AppConfig
import com.v2ray.ang.core.LauncherManager
import com.v2ray.ang.delta.DeltaSubscriptions
import com.v2ray.ang.handler.MmkvManager
import com.v2ray.ang.handler.SettingsManager
import com.v2ray.ang.helper.MessageHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {
    // The tile lives in the UI process and reuses the normal authenticated flow
    // when an Activity already exists (including while the shade is open).
    companion object {
        internal var tileActivity: java.lang.ref.WeakReference<MainActivity>? = null
    }
    internal fun tilePending():Boolean = attempting() || recoveryPending() || retryAt>0L
    internal fun tileCancel():Boolean {
        if(!tilePending())return false
        toggle()
        return true
    }
    internal fun tileConnect():Boolean {
        if(!ready||!stateKnown||starting||busy||transitioning||permissionPending||drain||pingRequest!=null||tilePending()){
            Toast.makeText(this,tr("لطفاً کمی صبر کنید.","Please wait for the current operation."),Toast.LENGTH_SHORT).show()
            return true
        }
        if(account==null||running)return false
        validateAccount(true)
        return true
    }
    private lateinit var repo: DeltaSubscriptions
    private lateinit var root: LinearLayout
    private lateinit var status: TextView
    private lateinit var trafficPanel: DeltaTrafficView
    private var trafficSample: LongArray? = null
    private var trafficAcceptAfter = 0L

    private fun clearTraffic() {
        trafficSample = null
        trafficAcceptAfter = SystemClock.elapsedRealtime()
        if (::trafficPanel.isInitialized) trafficPanel.show(0L, 0L)
    }

    private fun trafficAllowed(now: Long): Boolean {
        val a = account ?: return false
        return newsForeground && ready && stateKnown && running && !transitioning &&
            a.canConnect && a.remainingBytes > 0L && a.deadlineElapsed > now
    }

    private fun updateTraffic() {
        if (!::trafficPanel.isInitialized) return
        val now = SystemClock.elapsedRealtime()
        if (!trafficAllowed(now)) { clearTraffic(); return }
        val sample = trafficSample
        if (DeltaTraffic.fresh(sample, now, trafficAcceptAfter) && sample != null) {
            trafficPanel.show(sample[1], sample[2])
        } else {
            trafficSample = null
            trafficPanel.show(0L, 0L)
        }
    }
    private lateinit var connect: com.v2ray.ang.delta.DeltaPowerButton
    private lateinit var connectionTimer: LinearLayout
    private lateinit var connectionTimeText: TextView
    private var connectedSince = 0L
    private enum class Phase { IDLE, SWITCH, VERIFY, QUICK, START, FAILED }
    private var phase=Phase.IDLE
    private var attemptId=0L
    private var attemptJob:Job?=null
    private var attemptApi:DeltaAccountApi?=null
    private var permissionPending=false
    private var wantQuick=false
    private var drain=false
    private var failure=""
    private lateinit var statePill:TextView
    private lateinit var securityButton:Button
    private lateinit var securityNote:TextView
    private lateinit var startupVpnHelp:Button
    private lateinit var loginVpnHelp:Button
    private var daemonLockdown:Boolean?=null
    private var daemonAlwaysOn:Boolean?=null
    private var daemonSecurityAt=0L
    private var securityDialog:Dialog?=null
    private var securityShield:DeltaShieldView?=null
    private var securitySummary:TextView?=null
    private var securityQueryId=""
    private var securityQueryAt=0L
    private fun refreshSecurityState(){
        val now=SystemClock.elapsedRealtime()
        if(now-securityQueryAt<1000L)return
        securityQueryAt=now
        val id=java.util.UUID.randomUUID().toString()
        securityQueryId=id
        MessageHelper.sendMsg2ServiceForResult(this,security.QUERY,id){handled->
            if(isDestroyed||id!=securityQueryId)return@sendMsg2ServiceForResult
            if(!handled){daemonLockdown=null;daemonAlwaysOn=null;daemonSecurityAt=0L;updateSecurity()}
        }
    }
    private var lastSecurityRefresh=0L
    private var retryAt=0L
    private var retryCount=0
    private val security get()=com.v2ray.ang.delta.DeltaSecurity
    private fun lockdown():Boolean?{
        val age=SystemClock.elapsedRealtime()-daemonSecurityAt
        return if(daemonSecurityAt>0L&&age in 0L..8000L&&daemonLockdown!=null)daemonLockdown
        else security.lockdownSetting(this)
    }
    private fun recoveryPending()=security.recovering()
    private fun updateSecurity(){
        val systemLock=security.lockdownSetting(this)
        if(::startupVpnHelp.isInitialized)startupVpnHelp.visibility=if(starting&&restoreRetryAt>0L&&systemLock!=false)View.VISIBLE else View.GONE
        if(::loginVpnHelp.isInitialized)loginVpnHelp.visibility=if(systemLock==true)View.VISIBLE else View.GONE
        if(!::securityNote.isInitialized)return
        val lock=lockdown()
        securityShield?.apply{
            state=lock
            contentDescription=when(lock){true->tr("کیل سوئیچ فعال","Kill switch enabled");false->tr("کیل سوئیچ خاموش","Kill switch off");null->tr("وضعیت نامشخص","Status unknown")}
        }
        securitySummary?.apply{
            text=when(lock){true->tr("کیل سوئیچ فعال است","Kill switch enabled");false->tr("کیل سوئیچ غیرفعال است","Kill switch off");null->tr("برای تأیید وضعیت، به دلتا متصل شوید","Connect to Delta to verify status")}
            setTextColor(if(lock==true)green else muted)
        }
        val recovering=recoveryPending()||retryAt>0L
        securityNote.visibility=if(lock==true||recovering)View.VISIBLE else View.GONE
        securityNote.text=when{
            lock==true&&running->tr("🛡 کیل سوئیچ فعال است","🛡 Kill switch enabled")
            systemLock==true&&recovering->tr("🛡 اینترنت بدون VPN مسدود است؛ در حال بازیابی…","🛡 Non-VPN traffic blocked; recovering…")
            systemLock==true->tr("🛡 اینترنت بدون VPN مسدود است","🛡 Non-VPN traffic blocked")
            lock==true->tr("🛡 آخرین وضعیت: کیل سوئیچ فعال؛ تنظیمات سیستم را بررسی کنید.","🛡 Last status: kill switch on; verify in system settings.")
            else->tr("در حال تلاش برای اتصال مجدد…","Trying to reconnect…")
        }
        securityNote.setTextColor(if(lock==true&&!running)red else if(lock==true)green else muted)
        if(::securityButton.isInitialized)securityButton.text=tr("🛡 تنظیمات امنیتی","🛡 Security settings")
    }
    private fun openVpnSettings(){
        try{startActivity(Intent(android.provider.Settings.ACTION_VPN_SETTINGS))}
        catch(_:Exception){Toast.makeText(this,tr("تنظیمات گوشی ← اتصالات ← VPN","Phone settings → Network → VPN"),Toast.LENGTH_LONG).show()}
    }
    private fun showSecurity(){
        val surface=Color.parseColor("#121A30")
        val control=Color.parseColor("#192E4B")
        val line=Color.parseColor("#29364E")
        val direction=if(english)View.LAYOUT_DIRECTION_LTR else View.LAYOUT_DIRECTION_RTL
        val content=column().apply{
            layoutDirection=direction
            setPadding(dp(20),dp(20),dp(20),dp(18))
            background=shape(surface,22)
        }
        fun separator(){put(content,View(this).apply{setBackgroundColor(line)},16,-1,dp(1))}
        val heading=LinearLayout(this).apply{orientation=LinearLayout.HORIZONTAL;gravity=Gravity.CENTER_VERTICAL}
        heading.addView(DeltaShieldView(this).apply{state=true;contentDescription=tr("تنظیمات امنیتی","Security settings")},LinearLayout.LayoutParams(dp(30),dp(30)).apply{marginEnd=dp(6)})
        heading.addView(label(tr("تنظیمات امنیتی","Security settings"),21,fg,true),LinearLayout.LayoutParams(0,-2,1f))
        put(content,heading)
        separator()
        val lock=lockdown()
        val killRow=LinearLayout(this).apply{orientation=LinearLayout.HORIZONTAL;gravity=Gravity.CENTER_VERTICAL}
        val killText=column()
        put(killText,label("Kill Switch",19,fg,true).apply{gravity=Gravity.START})
        put(killText,label(tr("جلوگیری از عبور اینترنت بدون VPN","Block traffic outside VPN"),13,muted),5)
        killRow.addView(killText,LinearLayout.LayoutParams(0,-2,1f))
        val indicator=DeltaShieldView(this).apply{state=lock}
        securityShield=indicator
        killRow.addView(indicator,LinearLayout.LayoutParams(dp(30),dp(30)).apply{marginStart=dp(10)})
        put(content,killRow,16)
        val summary=label("",12,muted)
        securitySummary=summary
        put(content,summary,8)
        val dialog=Dialog(this)
        put(content,button(tr("تنظیمات VPN اندروید","Android VPN settings"),control){dialog.dismiss();openVpnSettings()},12)
        separator()
        val autoRow=LinearLayout(this).apply{orientation=LinearLayout.HORIZONTAL;gravity=Gravity.CENTER_VERTICAL}
        val autoText=column()
        put(autoText,label(tr("اتصال مجدد خودکار","Automatic recovery"),17,fg,true))
        put(autoText,label(tr("بازیابی اتصال هنگام اختلال","Recover connection on disruption"),13,muted),5)
        autoRow.addView(autoText,LinearLayout.LayoutParams(0,-2,1f))
        val auto=Switch(this).apply{
            contentDescription=tr("اتصال مجدد خودکار","Automatic recovery")
            isChecked=security.autoRecovery()
            val states=arrayOf(intArrayOf(android.R.attr.state_checked),intArrayOf())
            thumbTintList=ColorStateList.valueOf(Color.WHITE)
            trackTintList=ColorStateList(states,intArrayOf(Color.parseColor("#13B879"),Color.parseColor("#42516A")))
            setOnCheckedChangeListener{_,checked->security.setAutoRecovery(checked);if(!checked){retryAt=0L;retryCount=0};updateSecurity()}
        }
        autoRow.addView(auto,LinearLayout.LayoutParams(-2,-2).apply{marginStart=dp(12)})
        put(content,autoRow,17)
        put(content,label(tr("برای فعال‌سازی کیل سوئیچ، کنار Delta VPN در تنظیمات اندروید، VPN دائمی و مسدودسازی اتصال بدون VPN را روشن کنید. برای آزاد شدن اینترنت پس از قطع دستی، مسدودسازی را از همان‌جا خاموش کنید.","To enable the kill switch, turn on Always-on VPN and Block connections without VPN next to Delta VPN in Android settings. Disable blocking there to restore ordinary internet after disconnecting."),12,muted),17)
        put(content,button(tr("بستن","Close"),control){dialog.dismiss()},12)
        val scroll=ScrollView(this).apply{isFillViewport=false;addView(content)}
        dialog.setContentView(scroll)
        securityDialog=dialog
        dialog.setOnDismissListener{
            if(securityDialog===dialog){securityDialog=null;securityShield=null;securitySummary=null}
        }
        dialog.show()
        updateSecurity()
        refreshSecurityState()
        dialog.window?.apply{
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            val width=minOf(resources.displayMetrics.widthPixels-dp(32),dp(440))
            setLayout(width,-2)
        }
    }
    private fun scheduleRecovery(){
        if(!security.autoRecovery()||security.paused()||account?.canConnect!=true||(account?.remainingSeconds()?:0)<=0||lockdown()==true||daemonAlwaysOn==true)return
        if(retryCount>=3)return
        retryAt=SystemClock.elapsedRealtime()+minOf(30000L,3000L*(1L shl retryCount))
        retryCount++
        updateSecurity()
    }
    private fun attempting()=phase==Phase.SWITCH||phase==Phase.VERIFY||phase==Phase.QUICK||phase==Phase.START
    private lateinit var login: LinearLayout
    private lateinit var startup: LinearLayout
    private lateinit var startupStatus: TextView
    private var starting = true
    private var english = false
    private lateinit var shell: FrameLayout
    private lateinit var motion: DeltaMotionView
    private lateinit var drawer: FrameLayout
    private lateinit var accountName: TextView
    private lateinit var serverSection: LinearLayout
    private lateinit var serverPicker: Button
    private lateinit var quickButton: Button
    private lateinit var loginSpinner: ProgressBar
    private var manualLogin = false
    private var quickMode = false
    private var logoutPending = false
    private var openingContact = false
    private fun tr(fa: String, en: String) = if (english) en else fa
    override fun attachBaseContext(newBase: Context) {
        val en = newBase.getSharedPreferences("delta_ui", Context.MODE_PRIVATE).getString("language","fa") == "en"
        english = en
        val locale = Locale.forLanguageTag(if (en) "en" else "fa")
        val cfg = Configuration(newBase.resources.configuration)
        cfg.setLocale(locale); cfg.setLayoutDirection(locale)
        super.attachBaseContext(newBase.createConfigurationContext(cfg))
    }
    private lateinit var dashboard: LinearLayout
    private lateinit var password: EditText
    private var account: DeltaAccount? = null
    private lateinit var sessionStore: DeltaSessionStore
    private var restoreAttempted = false
    private var restoreRetryAt = 0L
    private var catalogPending = false
    private val accountApi = DeltaAccountApi()
    private var stateKnown = false
    private var stateQueryGeneration = 0
    private lateinit var loginStatus: TextView
    private lateinit var usageText: TextView
    private lateinit var usageDetail: TextView
    private lateinit var newsBell: Button
    private lateinit var newsBadge: TextView
    private var newsToken: String? = null
    private var newsFeed: DeltaNewsFeed? = null
    private var newsLoading = false
    private var newsGeneration = 0
    private var newsLastPoll = 0L
    private var newsDialog: Dialog? = null
    private var floatingDialog: Dialog? = null
    private val floatingShown = mutableSetOf<Long>()
    private var newsForeground = false

    private var usageStale=false
    private fun stableDeviceId():String? {
        val raw=runCatching{android.provider.Settings.Secure.getString(contentResolver,android.provider.Settings.Secure.ANDROID_ID)}.getOrNull()
            ?.trim()?.lowercase(Locale.US) ?: return null
        if(!raw.matches(Regex("[0-9a-f]{1,16}"))||raw.all{it=='0'}||raw=="9774d56d682e549c")return null
        val scoped="com.delta.vpn:device:v2:"+raw
        return java.security.MessageDigest.getInstance("SHA-256").digest(scoped.toByteArray(Charsets.UTF_8)).joinToString(""){"%02x".format(Locale.US,it.toInt() and 255)}
    }
    private fun legacyDeviceId():String? = getSharedPreferences("delta_device",Context.MODE_PRIVATE).getString("id",null)?.takeIf{it.matches(Regex("[a-f0-9]{64}"))}
    private fun deviceId():String {
        stableDeviceId()?.let{return it}
        val prefs=getSharedPreferences("delta_device",Context.MODE_PRIVATE)
        return legacyDeviceId() ?: ByteArray(32).also{java.security.SecureRandom().nextBytes(it)}.joinToString(""){"%02x".format(Locale.US,it.toInt() and 255)}.also{check(prefs.edit().putString("id",it).commit())}
    }
    private lateinit var deviceScreen:FrameLayout
    private lateinit var deviceList:LinearLayout
    private var deviceRequest=0
    private fun closeDevices(){deviceRequest++;deviceScreen.visibility=View.GONE}
    private fun showDevices(revoke:Long?=null){
        val token=account?.token?:return
        val request=++deviceRequest
        deviceScreen.visibility=View.VISIBLE
        deviceList.removeAllViews()
        put(deviceList,button(tr("بازگشت","Back"),panel){closeDevices()},0)
        put(deviceList,centered(tr("📱 دستگاه‌ها","📱 Devices"),23,fg,true),18)
        put(deviceList,centered(tr("در حال دریافت…","Loading…"),14,muted),18)
        lifecycleScope.launch {
            val result=withContext(Dispatchers.IO){runCatching{accountApi.devices(token,revoke)}}
            if(request!=deviceRequest||account?.token!=token)return@launch
            deviceList.removeAllViews()
            put(deviceList,button(tr("بازگشت","Back"),panel){closeDevices()},0)
            put(deviceList,centered(tr("📱 دستگاه‌ها","📱 Devices"),23,fg,true),18)
            result.onSuccess{r->
                val devices=r.getAsJsonArray("devices").map{it.asJsonObject}
                val current=r.get("current_id").asLong
                val limit=r.get("device_limit").asInt
                put(deviceList,centered(tr("دستگاه‌های ثبت‌شده: ","Registered devices: ")+devices.size+" / "+limit,16,fg),12)
                for(v in devices){
                    val id=v.get("id").asLong
                    val seen=java.text.DateFormat.getDateTimeInstance().format(java.util.Date(v.get("last_seen").asLong*1000))
                    val card=column().apply{background=shape(panel,16);setPadding(dp(16),dp(14),dp(16),dp(14))}
                    put(card,label(v.get("model").asString,17,fg,true))
                    if(id==current)put(card,label(tr("این دستگاه","This device"),13,green),6)
                    put(card,label(tr("آخرین فعالیت: ","Last activity: ")+seen,13,muted),8)
                    put(card,label(tr("مصرف مستقل: نامشخص","Individual usage: unavailable"),13,muted),6)
                    if(id!=current)put(card,button(tr("خروج دستگاه","Revoke device"),Color.parseColor("#A52F42")){
                        AlertDialog.Builder(this@MainActivity).setMessage(tr("نشست این دستگاه لغو شود؟","Revoke this device session?")).setPositiveButton(tr("خروج دستگاه","Revoke")){_,_->showDevices(id)}.setNegativeButton(tr("انصراف","Cancel"),null).show()
                    },12)
                    put(deviceList,card,14)
                }
                put(deviceList,button(tr("به‌روزرسانی","Refresh"),panel){showDevices()},16)
            }.onFailure{
                put(deviceList,centered(tr("دریافت دستگاه‌ها ناموفق بود.","Could not load devices."),14,muted),16)
                put(deviceList,button(tr("تلاش مجدد","Retry")){showDevices()},12)
            }
        }
    }
    private var lastPoll = 0L
    private var usagePoll: Job? = null
    private val catalogLock = Any()
    private fun cancelUsagePoll(){
        usagePoll?.cancel(); usagePoll=null
    }
    private fun clearCatalog(){ synchronized(catalogLock){repo.clear()} }
    private lateinit var expiry: TextView
    private lateinit var usageBar: ProgressBar
    private lateinit var pingButton: Button
    private var pingRequest: String? = null
    // Active tunnel measurements never own the catalog batch or block entitlement polling.
    private var runningGuid: String? = null
    private var activePingRequest: String? = null
    private var activePingGuid: String? = null
    private var activeLiveDelay: Long? = null
    private var activePingFailed = false
    private var nextActivePingAt = 0L
    private var catalogPingExpiresAt=0L
    private var activePingMeasuredAt=0L
    private lateinit var activePingLabel: TextView
    private val delays = mutableMapOf<String, Long>()
    // Memory-only digests of the exact profile (including raw custom configuration).
    private val pingFingerprints = mutableMapOf<String, String>()
    private var pingTargets = emptySet<String>()
    private var pingProgressAt = 0L
    private val pingIdleLimitMs = 90000L
    private val green = Color.parseColor("#50D39A")
    private val yellow = Color.parseColor("#F3C95C")
    private val red = Color.parseColor("#F47C83")
    private val navy = Color.parseColor("#0D1524")
    private lateinit var importButton: Button
    private lateinit var appUpdateButton: Button
    private var appUpdate: DeltaAppUpdate? = null
    private var appUpdateLoading = false
    private var appUpdateLastPoll = -60000L
    private fun installedVersion():String = runCatching{packageManager.getPackageInfo(packageName,0).versionName.orEmpty()}.getOrDefault("")
    private lateinit var clearButton: Button
    private lateinit var input: EditText
    private lateinit var servers: LinearLayout
    private var running = false
    private var busy = false
    private var transitioning = false
    private var ready = false
    private val timer = Handler(Looper.getMainLooper())
    private val blue = Color.parseColor("#3478F6")
    private val fg = Color.parseColor("#EAF0FC")
    private val muted = Color.parseColor("#A6B6D0")
    private val panel = Color.parseColor("#17263D")
    private val timeout = Runnable {
        if(attempting())endAttempt(true,tr("مهلت اتصال پایان یافت.","Connection timed out."))
        else { transitioning=false;logoutPending=false;render(tr("پاسخ سرویس دریافت نشد.","VPN service did not respond."));queryState() }
    }
    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.getIntExtra("key", 0)) {
                com.v2ray.ang.delta.DeltaSecurity.MESSAGE -> {
                    val flags=intent.getStringExtra("content").orEmpty()
                    if(flags.length==2&&flags.all{it=='0'||it=='1'}){
                        daemonAlwaysOn=flags[0]=='1'
                        daemonLockdown=flags[0]=='1'&&flags[1]=='1'
                        daemonSecurityAt=SystemClock.elapsedRealtime()
                        updateSecurity()
                    }
                }
                DeltaTraffic.MESSAGE -> {
                    val now = SystemClock.elapsedRealtime()
                    val sample = intent.getLongArrayExtra(DeltaTraffic.EXTRA)
                    if (trafficAllowed(now) && DeltaTraffic.fresh(sample, now, trafficAcceptAfter) &&
                        (trafficSample?.get(0) ?: -1L) <= (sample?.get(0) ?: -1L)) {
                        trafficSample = sample
                        updateTraffic()
                    }
                }
                AppConfig.MSG_MEASURE_DELAY_RESULT, AppConfig.MSG_MEASURE_DELAY_CANCEL -> {
                    val request=activePingRequest
                    if(request!=null && intent.getStringExtra(MessageHelper.EXTRA_REQUEST_ID)==request){
                        @Suppress("DEPRECATION")
                        val result=intent.getSerializableExtra("content") as? ConnectionTestResult
                        finishActivePing(request,result?.delayMillis ?: -1L)
                    }
                }
                AppConfig.MSG_MEASURE_CONFIG_SUCCESS -> {
                    if (pingRequest != null && intent.getStringExtra(MessageHelper.EXTRA_REQUEST_ID) == pingRequest) {
                        @Suppress("DEPRECATION")
                        val result = intent.getSerializableExtra("content") as? RealPingResult
                        if (result != null && result.guid in pingTargets) {
                            pingProgressAt=android.os.SystemClock.elapsedRealtime()
                            recordPing(result.guid,result.delayMillis)
                            render(pingBatchStatus())
                        }
                    }
                }
                AppConfig.MSG_MEASURE_CONFIG_NOTIFY -> {
                    if (pingRequest != null && intent.getStringExtra(MessageHelper.EXTRA_REQUEST_ID) == pingRequest) {
                        pingProgressAt=android.os.SystemClock.elapsedRealtime()
                    }
                }
                AppConfig.MSG_MEASURE_CONFIG_FINISH, AppConfig.MSG_MEASURE_CONFIG_CANCEL -> {
                    if (pingRequest != null && intent.getStringExtra(MessageHelper.EXTRA_REQUEST_ID) == pingRequest) {
                        val complete = intent.getIntExtra("key",0) == AppConfig.MSG_MEASURE_CONFIG_FINISH && pingTargets.all{it in delays}
                        pingRequest = null
                        catalogPingExpiresAt=SystemClock.elapsedRealtime()+15000L
                        if (quickMode && complete) finishQuick() else {
                            quickMode = false
                            if(phase==Phase.QUICK){endAttempt(true,tr("تست سرورها ناموفق بود.","Server test failed."));return}
                            val ok=pingTargets.count{(delays[it]?:-1L)>=0L}
                            val total=pingTargets.size
                            render(if (complete) tr("تست کامل شد؛ $ok از $total پاسخ دادند.","Test complete: $ok of $total responded.") else tr("تست ناتمام؛ $ok از $total پاسخ دادند.","Test incomplete: $ok of $total responded."))
                        }
                    }
                }
                AppConfig.MSG_STATE_RUNNING, AppConfig.MSG_STATE_START_SUCCESS -> {
                    if(drain){stopPendingService();return}
                    if(attempting()&&phase!=Phase.START)return
                    if(running&&transitioning&&intent.getIntExtra("key",0)==AppConfig.MSG_STATE_RUNNING)return
                    phase=Phase.IDLE;failure="";retryAt=0L;retryCount=0
                    if (!running || transitioning) clearTraffic()
                    val now=SystemClock.elapsedRealtime()
                    val previousSince=connectedSince
                    val payload=intent.getStringExtra("content").orEmpty().split('|',limit=2)
                    val serviceStart=payload.firstOrNull()?.toLongOrNull()
                    if(serviceStart!=null && serviceStart in 1L..now)connectedSince=serviceStart
                    else if(!running || connectedSince==0L)connectedSince=now
                    val guid=payload.getOrNull(1)?.takeIf{it.isNotBlank()}
                    if(!running || previousSince!=connectedSince || runningGuid!=guid){
                        resetActivePing()
                        runningGuid=guid
                        if(delays.isNotEmpty())catalogPingExpiresAt=SystemClock.elapsedRealtime()+15000L
                    }
                    // If the tunnel started outside this screen, stop any disconnected batch.
                    if(pingRequest!=null){
                        pingRequest=null;quickMode=false
                        MessageHelper.sendMsg2TestService(this@MainActivity,TestServiceMessage(AppConfig.MSG_MEASURE_CONFIG_CANCEL))
                    }
                    stateQueryGeneration++; stateKnown = true; running = true; transitioning = false; timer.removeCallbacks(timeout)
                    render(tr("اتصال برقرار است","Connected")); maybeRestore()
                    maybeTestActivePing()
                }
                AppConfig.MSG_STATE_NOT_RUNNING, AppConfig.MSG_STATE_STOP_SUCCESS -> {
                    if(attempting()&&phase!=Phase.START)return
                    if(phase==Phase.START){endAttempt(true,tr("سرویس اتصال متوقف شد.","VPN service stopped."));return}
                    val unexpected=running&&!transitioning&&!logoutPending&&!security.paused()
                    resetActivePing()
                    if(running||transitioning||intent.getIntExtra("key",0)==AppConfig.MSG_STATE_STOP_SUCCESS){
                        clearPingHistory();pingTargets=emptySet()
                    }
                    connectedSince=0L; stateQueryGeneration++; stateKnown = true; running = false; transitioning = false; timer.removeCallbacks(timeout)
                    if(unexpected)scheduleRecovery()
                    if (logoutPending) { logoutPending=false; signOut() }
                    else { render(if (account == null) tr("نام کاربری و رمز عبور را وارد کنید.","Enter username and password.") else tr("قطع اتصال","Disconnect")); maybeRestore() }
                }
                AppConfig.MSG_STATE_START_FAILURE -> {
                    resetActivePing()
                    clearPingHistory();pingTargets=emptySet()
                    connectedSince=0L; stateQueryGeneration++; stateKnown = true; running = false; transitioning = false; timer.removeCallbacks(timeout)
                    if(!drain)endAttempt(true,tr("اتصال ناموفق بود؛ سرور دیگری را امتحان کنید.","Connection failed. Try another server.")); maybeRestore()
                }
            }
        }
    }
    private val permission = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        permissionPending=false
        if(phase==Phase.SWITCH){
            if(it.resultCode==RESULT_OK)verifyAttempt(attemptId)
            else endAttempt(true,tr("مجوز VPN داده نشد؛ تنظیمات VPN دائمی را بررسی کنید.","VPN permission denied; check always-on VPN settings."))
        }else render()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        tileActivity=java.lang.ref.WeakReference(this)
        repo = DeltaSubscriptions(this)
        sessionStore = DeltaSessionStore(this)
        window.statusBarColor = navy
        window.navigationBarColor = navy
        window.decorView.systemUiVisibility = 0
        shell = FrameLayout(this).apply { setBackgroundColor(navy); layoutDirection=if(english) View.LAYOUT_DIRECTION_LTR else View.LAYOUT_DIRECTION_RTL }
        motion = DeltaMotionView(this)
        shell.addView(motion,FrameLayout.LayoutParams(-1,-1))
        val scroll = ScrollView(this).apply {
            setBackgroundColor(Color.TRANSPARENT)
            isFillViewport = true
            clipToPadding = false
        }
        root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; layoutDirection = if(english) View.LAYOUT_DIRECTION_LTR else View.LAYOUT_DIRECTION_RTL
            setPadding(dp(24), dp(18), dp(24), dp(24))
        }
        scroll.addView(root); shell.addView(scroll,FrameLayout.LayoutParams(-1,-1)); setContentView(shell)
        ViewCompat.setOnApplyWindowInsetsListener(shell) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
        ViewCompat.requestApplyInsets(shell)

        startup = column().apply { gravity = Gravity.CENTER_HORIZONTAL }
        login = column().apply { visibility = View.GONE }
        dashboard = column().apply { visibility = View.GONE }
        add(startup)
        add(login)
        add(dashboard)
        (login.layoutParams as LinearLayout.LayoutParams).weight=1f
        (dashboard.layoutParams as LinearLayout.LayoutParams).weight=1f

        put(startup, roundLogo(), 0, dp(104), dp(104), Gravity.CENTER_HORIZONTAL)
        put(startup, centered("DELTA VPN", 29, fg, true), 18)
        val loader = ProgressBar(this).apply { indeterminateTintList = ColorStateList.valueOf(blue) }
        put(startup, loader, 28, dp(30), dp(30), Gravity.CENTER_HORIZONTAL)
        startupStatus = centered(tr("در حال آماده‌سازی…","Preparing…"), 14, muted)
        put(startup, startupStatus, 14)
        startupVpnHelp=button(tr("رفع مسدودسازی اینترنت","Restore internet access"),panel){openVpnSettings()}.apply{visibility=View.GONE}
        put(startup,startupVpnHelp,14)

        put(login, centered("DELTA VPN", 29, fg, true), 16)
        put(login, roundLogo(), 14, dp(88), dp(88), Gravity.CENTER_HORIZONTAL)
        put(login, centered(tr("به دلتا خوش آمدید","Welcome to Delta"), 15, muted), 18)
        input = EditText(this).apply {
            hint = tr("نام کاربری","Username")
            setHintTextColor(muted); setTextColor(fg)
            setSingleLine(true); inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_NORMAL
            textDirection = View.TEXT_DIRECTION_LTR; layoutDirection = View.LAYOUT_DIRECTION_LTR
            isSaveEnabled = false
            setPadding(dp(15),dp(16),dp(15),dp(16)); background = shape(panel, 14, Color.parseColor("#394A64"))
        }
        put(login, input, 14)
        password = EditText(this).apply {
            hint = tr("رمز عبور","Password"); setHintTextColor(muted); setTextColor(fg)
            setSingleLine(true); inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            textDirection = View.TEXT_DIRECTION_LTR; layoutDirection = View.LAYOUT_DIRECTION_LTR
            isSaveEnabled = false
            setPadding(dp(15),dp(16),dp(15),dp(16)); background = shape(panel,14,Color.parseColor("#394A64"))
        }
        put(login, password, 12)
        importButton = button(tr("ورود به حساب","Sign in")) { signIn() }
        val signRow=FrameLayout(this)
        signRow.addView(importButton,FrameLayout.LayoutParams(-1,dp(54)))
        loginSpinner=ProgressBar(this).apply {
            indeterminateTintList=ColorStateList.valueOf(Color.WHITE);visibility=View.GONE
        }
        signRow.addView(loginSpinner,FrameLayout.LayoutParams(dp(22),dp(22),Gravity.CENTER))
        put(login,signRow,16)
        loginStatus = centered(tr("در حال آماده‌سازی موتور اتصال…","Preparing VPN engine…"), 14, muted)
        put(login, loginStatus, 18)
        login.addView(View(this),LinearLayout.LayoutParams(1,0,1f))
        put(login,button(tr("زبان: فارسی / English","Language: English / فارسی"),panel){chooseLanguage()},18)
        val contacts=LinearLayout(this).apply { orientation=LinearLayout.HORIZONTAL }
        contacts.addView(button(tr("خرید اشتراک","Buy subscription"),panel){openContact("purchase")},LinearLayout.LayoutParams(0,dp(50),1f).apply { marginEnd=dp(8) })
        contacts.addView(button(tr("پشتیبانی","Support"),panel){openContact("support")},LinearLayout.LayoutParams(0,dp(50),1f))
        put(login,contacts,10)
        loginVpnHelp=button(tr("رفع مسدودسازی اینترنت","Restore internet access"),panel){openVpnSettings()}.apply{visibility=View.GONE}
        put(login,loginVpnHelp,10)
        put(login, centered("v"+installedVersion(), 11, muted), 20)

        val menuButton=button("☰",panel){showDrawer()}
        menuButton.contentDescription=tr("منوی حساب","Account menu")
        val header=LinearLayout(this).apply { orientation=LinearLayout.HORIZONTAL; gravity=Gravity.CENTER_VERTICAL }
        // Symmetric header slots keep the brand exactly centered between menu and bell.
        val menuFrame=FrameLayout(this)
        menuFrame.addView(menuButton,FrameLayout.LayoutParams(dp(52),dp(48),Gravity.CENTER))
        header.addView(menuFrame,LinearLayout.LayoutParams(dp(64),dp(56)))
        val headerTitle=centered("DELTA VPN",26,fg,true).apply{
            textDirection=View.TEXT_DIRECTION_LTR
            gravity=Gravity.CENTER
            maxLines=1
            includeFontPadding=false
            androidx.core.widget.TextViewCompat.setAutoSizeTextTypeUniformWithConfiguration(
                this,14,26,1,android.util.TypedValue.COMPLEX_UNIT_SP)
        }
        header.addView(headerTitle,LinearLayout.LayoutParams(0,dp(56),1f))
        val bellFrame=FrameLayout(this).apply { clipChildren=false;clipToPadding=false }
        newsBell=button("🔔",panel){showNewsInbox()}.apply{
            contentDescription=tr("اطلاع‌رسانی","Announcements")
            // Native Button's animated Z can cover the overlay, even if it is
            // added earlier. Keep both header button and its badge at fixed Z.
            stateListAnimator=null
            elevation=0f
            translationZ=0f
        }
        bellFrame.addView(newsBell,FrameLayout.LayoutParams(dp(52),dp(48),Gravity.CENTER))
        newsBadge=centered("",12,Color.WHITE,true).apply{
            background=shape(Color.parseColor("#D93243"),12,navy)
            minWidth=dp(24)
            setPadding(dp(5),0,dp(5),0)
            includeFontPadding=false
            maxLines=1
            gravity=Gravity.CENTER
            elevation=dp(8).toFloat()
            visibility=View.GONE
            isClickable=false
            isFocusable=false
            importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        bellFrame.addView(newsBadge,FrameLayout.LayoutParams(-2,dp(24),Gravity.TOP or Gravity.END).apply {
            topMargin=dp(1)
            marginEnd=dp(1)
        })
        newsBadge.bringToFront()
        header.addView(bellFrame,LinearLayout.LayoutParams(dp(64),dp(56)))
        put(dashboard,header)
        // Fixed gaps prevent the logo touching the traffic panel on shorter screens.
        put(dashboard, roundLogo(), 18, dp(74), dp(74), Gravity.CENTER_HORIZONTAL)
        val quota = column().apply {
            background = shape(panel, 18); setPadding(dp(16),dp(15),dp(16),dp(15))
        }
        put(quota, centered(tr("حجم باقی‌مانده اشتراک اختصاصی","Remaining subscription data"), 14, muted))
        usageText = centered("—", 25, fg, true).apply { textDirection = View.TEXT_DIRECTION_LTR }
        put(quota, usageText, 8)
        usageDetail = centered("—", 12, muted)
        put(quota, usageDetail, 6)
        usageBar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 1000
            progressTintList = ColorStateList.valueOf(blue)
            progressBackgroundTintList = ColorStateList.valueOf(Color.parseColor("#34445D"))
            layoutDirection = View.LAYOUT_DIRECTION_LTR
        }
        put(quota, usageBar, 10, -1, dp(8))
        expiry = centered(tr("اعتبار: نامشخص","Validity: unknown"), 13, green)
        put(quota, expiry, 10)

        trafficPanel = DeltaTrafficView(this, english)
        dashboard.addView(trafficPanel, LinearLayout.LayoutParams(-1, dp(54)).apply {
            topMargin = dp(18); leftMargin = dp(17); rightMargin = dp(17); gravity = Gravity.CENTER_HORIZONTAL
        })
        connect = com.v2ray.ang.delta.DeltaPowerButton(this).apply {
            isFocusable = true
            contentDescription = tr("اتصال یا قطع اتصال","Connect or disconnect")
            setPadding(0,0,0,0)
            stateListAnimator = null
            setOnClickListener { performHapticFeedback(android.view.HapticFeedbackConstants.VIRTUAL_KEY); toggle() }
        }
        val powerSize=minOf(dp(238),(resources.displayMetrics.widthPixels*0.66f).toInt())
        put(dashboard, connect, 8, powerSize, powerSize, Gravity.CENTER_HORIZONTAL)
        status = centered(tr("برای اتصال لمس کنید","Tap to connect"), 14, muted)
        statePill=centered("",18,fg,true).apply{setPadding(dp(18),dp(8),dp(18),dp(8))}
        put(dashboard,statePill,0,-2,-2,Gravity.CENTER_HORIZONTAL)
        put(dashboard,status,5)
        activePingLabel=centered("",14,Color.parseColor("#80E7FF"),true).apply{
            visibility=View.GONE
            accessibilityLiveRegion=View.ACCESSIBILITY_LIVE_REGION_NONE
        }
        put(dashboard,activePingLabel,5)
        connectionTimer=column().apply {
            gravity=Gravity.CENTER
            background=GradientDrawable(GradientDrawable.Orientation.TL_BR,
                intArrayOf(Color.parseColor("#183859"),Color.parseColor("#09152D"),Color.parseColor("#102643"))).apply{
                cornerRadius=dp(24).toFloat();setStroke(dp(1),Color.parseColor("#39DFFF"))
            }
            setPadding(dp(22),dp(7),dp(22),dp(7))
            visibility=View.GONE
            importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_YES
        }
        put(connectionTimer,centered(tr("مدت اتصال","Connection duration"),12,Color.parseColor("#B6DEFF"),true))
        connectionTimeText=centered("00:00:00",25,Color.parseColor("#C7F8FF"),true).apply{
            typeface=Typeface.MONOSPACE
            textDirection=View.TEXT_DIRECTION_LTR
            setShadowLayer(dp(5).toFloat(),0f,0f,Color.parseColor("#15BFFF"))
            includeFontPadding=false
            accessibilityLiveRegion=View.ACCESSIBILITY_LIVE_REGION_NONE
        }
        put(connectionTimer,connectionTimeText,2)
        put(dashboard,connectionTimer,7,-2,-2,Gravity.CENTER_HORIZONTAL)
        securityNote=centered("",13,muted,true).apply{visibility=View.GONE}
        put(dashboard,securityNote,8)

        val serverPanel=column().apply {
            background=serverGradient("#E91B2B4D","#F00C172D",28,"#496AA1")
            setPadding(dp(10),dp(10),dp(10),dp(14))
        }
        put(serverPanel,View(this).apply {
            background=shape(Color.parseColor("#8EA6C8"),4)
            importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO
        },0,dp(36),dp(4),Gravity.CENTER_HORIZONTAL)
        serverPicker=button(tr("🌐 سرورهای قابل اتصال","🌐 Available servers")+"  ▴",panel) {
            val show=serverSection.visibility!=View.VISIBLE
            serverSection.animate().cancel()
            serverSection.visibility=if(show)View.VISIBLE else View.GONE
            serverPicker.text=tr("🌐 سرورهای قابل اتصال","🌐 Available servers")+if(show)"  ▴" else "  ▾"
            if(show){serverSection.alpha=0f;serverSection.translationY=-dp(8).toFloat();serverSection.animate().alpha(1f).translationY(0f).setDuration(220).start()}
        }.apply {
            backgroundTintList=null; stateListAnimator=null
            background=serverGradient("#126DA8","#15468B",24,"#20DFFF")
            setTextColor(Color.WHITE);textSize=16f
            minWidth=0;setPadding(dp(8),0,dp(8),0)
        }
        put(serverPanel,serverPicker,10,-1,dp(48))
        serverSection=column().apply { visibility=View.VISIBLE }
        quickButton=button(tr("⚡ اتصال سریع","⚡ Quick connect")){validateAccount(false,true)}.apply {
            backgroundTintList=null;stateListAnimator=null
            background=serverGradient("#139CEB","#154BE4",16,"#20DFFF")
            minWidth=0;textSize=14f;setTextColor(Color.WHITE);setPadding(dp(4),0,dp(4),0)
        }
        pingButton=button(tr("📶 تست پینگ","📶 Ping"),panel){testServers()}.apply {
            backgroundTintList=null;stateListAnimator=null
            background=serverGradient("#31496A","#19263F",16,"#496283")
            minWidth=0;textSize=13f;setTextColor(Color.WHITE);setPadding(dp(4),0,dp(4),0)
        }
        val serverActions=LinearLayout(this).apply{
            orientation=LinearLayout.HORIZONTAL;gravity=Gravity.CENTER_VERTICAL
            layoutDirection=View.LAYOUT_DIRECTION_LTR
        }
        serverActions.addView(pingButton,LinearLayout.LayoutParams(0,dp(48),1f).apply{rightMargin=dp(8)})
        serverActions.addView(quickButton,LinearLayout.LayoutParams(0,dp(48),1.25f))
        put(serverSection,serverActions,12)
        servers=column();put(serverSection,servers,4)
        put(serverPanel,serverSection)
        put(dashboard,serverPanel,20)
        dashboard.addView(View(this),LinearLayout.LayoutParams(1,0,1f))
        put(dashboard, centered("v"+installedVersion(),11,muted),16)

        drawer=FrameLayout(this).apply { setBackgroundColor(0x99000000.toInt());visibility=View.GONE;setOnClickListener{hideDrawer()} }
        val drawerScroll=ScrollView(this).apply { isFillViewport=true;setBackgroundColor(navy);isClickable=true }
        val width=minOf(dp(320),(resources.displayMetrics.widthPixels*0.86f).toInt())
        drawer.addView(drawerScroll,FrameLayout.LayoutParams(width,-1,Gravity.START))
        val menu=column().apply {setPadding(dp(16),dp(16),dp(16),dp(18));isClickable=true}
        drawerScroll.addView(menu)
        put(menu,centered(tr("حساب کاربری","My account"),19,fg,true))
        put(menu,quota,18)
        accountName=centered("—",14,fg,true);put(menu,accountName,16)
        put(menu,button(tr("📱 دستگاه‌ها","📱 Devices"),panel){showDevices()},12)
        securityButton=button(tr("🛡 تنظیمات امنیتی","🛡 Security settings"),panel){showSecurity()}
        put(menu,securityButton,10)
        put(menu,button(tr("تغییر زبان","Change language"),panel){chooseLanguage()},18)
        put(menu,button(tr("پشتیبانی","Support"),panel){openContact("support")},10)
        put(menu,button(tr("خرید اشتراک","Buy subscription"),panel){openContact("purchase")},10)
        appUpdateButton=button(tr("⬇ دریافت نسخه جدید برنامه","⬇ Download app update"),blue){openAppUpdate()}.apply{visibility=View.GONE}
        put(menu,appUpdateButton,10)
        clearButton=button(tr("خروج از حساب","Sign out"),Color.parseColor("#A52F42")){requestSignOut()}
        put(menu,clearButton,10)
        put(menu,centered("v"+installedVersion(),11,muted),16)
        shell.addView(drawer,FrameLayout.LayoutParams(-1,-1))
        deviceScreen=FrameLayout(this).apply{setBackgroundColor(navy);visibility=View.GONE;isClickable=true}
        val deviceScroll=ScrollView(this).apply{isFillViewport=true}
        deviceList=column().apply{setPadding(dp(24),dp(18),dp(24),dp(24))}
        deviceScroll.addView(deviceList)
        deviceScreen.addView(deviceScroll,FrameLayout.LayoutParams(-1,-1))
        shell.addView(deviceScreen,FrameLayout.LayoutParams(-1,-1))
        onBackPressedDispatcher.addCallback(this,object:OnBackPressedCallback(true){
            override fun handleOnBackPressed(){
                if(deviceScreen.visibility==View.VISIBLE)closeDevices()
                else if(drawer.visibility==View.VISIBLE)hideDrawer()
                else if(serverSection.visibility==View.VISIBLE){serverSection.visibility=View.GONE;serverPicker.text=tr("🌐 سرورهای قابل اتصال","🌐 Available servers")+"  ▾"}
                else {isEnabled=false;onBackPressedDispatcher.onBackPressed();isEnabled=true}
            }
        })
        ContextCompat.registerReceiver(this, receiver, IntentFilter(AppConfig.BROADCAST_ACTION_ACTIVITY), ContextCompat.RECEIVER_NOT_EXPORTED)
        render(tr("در حال آماده‌سازی موتور اتصال…","Preparing VPN engine…"))
        lifecycleScope.launch {
            try {
                withContext(Dispatchers.IO) { SettingsManager.initAssets(this@MainActivity, assets) }
                ready = true; render(tr("در انتظار بررسی وضعیت اتصال…","Checking VPN status…")); queryState()
            } catch (_: Exception) { starting = false; render(tr("آماده‌سازی موتور اتصال ناموفق بود.","VPN engine initialization failed.")) }
        }
        timer.post(expiryTick)
        if (android.os.Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 12)
        }
    }

    override fun onResume() { super.onResume(); daemonLockdown=null;daemonAlwaysOn=null;daemonSecurityAt=0L;securityQueryAt=0L;updateSecurity();refreshSecurityState();clearTraffic(); newsForeground=true;motion.active=true;motion.invalidate(); if(::connect.isInitialized)connect.setForegroundVisible(true); updateConnectionTimer(); if (ready && !attempting() && !drain) queryState(); refreshNews(true) }
    override fun onPause() { newsForeground=false;clearTraffic();motion.active=false;if(::connect.isInitialized)connect.setForegroundVisible(false);super.onPause() }
    private fun showDrawer() {
        drawer.visibility=View.VISIBLE
        updateSecurity()
        refreshAppUpdate(true)
        val child=drawer.getChildAt(0)
        child.translationX=if(english)-child.width.toFloat() else child.width.toFloat()
        child.animate().translationX(0f).setDuration(220).start()
    }
    private fun hideDrawer(){drawer.visibility=View.GONE;if(::deviceScreen.isInitialized)closeDevices()}
    private fun renderAppUpdate(){
        if(!::appUpdateButton.isInitialized)return
        val u=appUpdate
        appUpdateButton.visibility=if(u!=null&&account!=null)View.VISIBLE else View.GONE
        appUpdateButton.isEnabled=!appUpdateLoading
        if(u!=null)appUpdateButton.text=tr("⬇ دانلود نسخه جدید "+u.version,"⬇ Download version "+u.version)
    }
    private fun refreshAppUpdate(force:Boolean=false,open:Boolean=false){
        if(!::appUpdateButton.isInitialized||appUpdateLoading||!newsForeground||account==null)return
        val now=SystemClock.elapsedRealtime()
        if(!force&&now-appUpdateLastPoll<60000L)return
        // Prevent duplicate polling and discard a failed/disabled response.
        appUpdateLoading=true;appUpdateLastPoll=now;renderAppUpdate()
        val token=account?.token
        val installed=installedVersion()
        lifecycleScope.launch {
            val result=withContext(Dispatchers.IO){runCatching{accountApi.availableUpdate(installed)}}
            appUpdateLoading=false
            appUpdate=if(account?.token==token)result.getOrNull() else null
            renderAppUpdate()
            if(open&&newsForeground&&account?.token==token){
                val u=appUpdate
                if(u==null){Toast.makeText(this@MainActivity,tr("نسخه جدید در دسترس نیست یا بررسی ناموفق بود.","No update available or check failed."),Toast.LENGTH_LONG).show();return@launch}
                AlertDialog.Builder(this@MainActivity)
                    .setTitle(tr("نسخه جدید "+u.version,"New version "+u.version))
                    .setMessage(tr("فایل رسمی در مرورگر دانلود می‌شود. پس از دانلود، نصب را تأیید کنید؛ نسخه قبلی را حذف نکنید.","Download the official APK in your browser, then confirm installation. Do not uninstall the existing app."))
                    .setPositiveButton(tr("دانلود","Download")){_,_->
                        if(appUpdate==u&&account?.token==token)runCatching{startActivity(Intent(Intent.ACTION_VIEW,Uri.parse(u.url)))}
                            .onFailure{Toast.makeText(this@MainActivity,tr("باز کردن لینک ناموفق بود.","Could not open download."),Toast.LENGTH_LONG).show()}
                    }.setNegativeButton(tr("بعداً","Later"),null).show()
            }
        }
    }
    private fun openAppUpdate(){refreshAppUpdate(true,true)}
    private fun chooseLanguage() {
        if(busy||transitioning||pingRequest!=null){Toast.makeText(this,tr("ابتدا عملیات فعلی را تمام کنید.","Finish the current operation first."),Toast.LENGTH_SHORT).show();return}
        AlertDialog.Builder(this).setTitle(tr("انتخاب زبان","Choose language"))
            .setSingleChoiceItems(arrayOf("فارسی","English"),if(english)1 else 0){ dialog,index ->
                dialog.dismiss()
                if((index==1)!=english){
                    getSharedPreferences("delta_ui",Context.MODE_PRIVATE).edit().putString("language",if(index==1)"en" else "fa").apply()
                    recreate()
                }
            }.setNegativeButton(tr("انصراف","Cancel"),null).show()
    }
    private fun openContact(kind:String){
        if(openingContact)return
        openingContact=true
        lifecycleScope.launch {
            val result=withContext(Dispatchers.IO){runCatching{accountApi.contacts()[kind].orEmpty()}}
            openingContact=false
            result.onSuccess { name ->
                if(name.isBlank())Toast.makeText(this@MainActivity,tr("آیدی هنوز تنظیم نشده است.","This contact is not configured yet."),Toast.LENGTH_LONG).show()
                else runCatching {startActivity(Intent(Intent.ACTION_VIEW,Uri.parse("https://t.me/"+name)))}
                    .onFailure{Toast.makeText(this@MainActivity,tr("باز کردن تلگرام ناموفق بود.","Unable to open Telegram."),Toast.LENGTH_LONG).show()}
            }.onFailure{Toast.makeText(this@MainActivity,tr("دریافت آیدی ناموفق بود؛ دوباره تلاش کنید.","Could not load contact. Try again."),Toast.LENGTH_LONG).show()}
        }
    }
    private fun requestSignOut(){
        if(busy||transitioning||pingRequest!=null||attempting()||recoveryPending())return
        if(running){
            logoutPending=true;toggle()
        }else signOut()
    }
    override fun onDestroy() {
        if(tileActivity?.get()===this)tileActivity=null
        securityDialog?.dismiss()
        attemptJob?.cancel();attemptApi?.cancelPending();if(phase==Phase.START&&!running)stopPendingService();cancelUsagePoll();newsForeground=false;clearNews();if(::connect.isInitialized)connect.setForegroundVisible(false)
        if (pingRequest != null) MessageHelper.sendMsg2TestService(this, TestServiceMessage(AppConfig.MSG_MEASURE_CONFIG_CANCEL))
        resetActivePing()
        timer.removeCallbacksAndMessages(null)
        MessageHelper.sendMsg2Service(this, AppConfig.MSG_UNREGISTER_CLIENT, "")
        unregisterReceiver(receiver); super.onDestroy()
    }
    private fun queryState() {
        if(attempting())return
        val generation = ++stateQueryGeneration
        // With the daemon stopped there is no dynamic receiver to answer a normal broadcast.
        // The ordered broadcast reports this explicitly instead of waiting indefinitely.
        MessageHelper.sendMsg2ServiceForResult(this, AppConfig.MSG_REGISTER_CLIENT, "") { handled ->
            if (isFinishing || isDestroyed || generation != stateQueryGeneration) return@sendMsg2ServiceForResult
            if (!handled) {
                val wasRunning=running&&!transitioning
                if(wasRunning)scheduleRecovery()
                if(running){clearPingHistory();pingTargets=emptySet()}
                stateKnown = true
                running = false
                resetActivePing()
                connectedSince=0L
                transitioning = false
                timer.removeCallbacks(timeout)
                render(if (busy) null else if (account == null) tr("نام کاربری و رمز عبور را وارد کنید.","Enter username and password.") else tr("برای اتصال لمس کنید","Tap to connect")); maybeRestore()
            } else if (!stateKnown) {
                timer.postDelayed({
                    if (!isFinishing && !isDestroyed && generation == stateQueryGeneration && !stateKnown) {
                        starting = false
                        render(tr("وضعیت سرویس نامشخص است؛ یک بار دوباره تلاش کنید.","VPN state unknown. Please retry."))
                    }
                }, 3000)
            }
        }
    }
    private fun dp(n: Int) = (n * resources.displayMetrics.density).toInt()
    private fun shape(color: Int, radius: Int = 14, stroke: Int? = null) = GradientDrawable().apply {
        setColor(color); cornerRadius = dp(radius).toFloat()
        stroke?.let { setStroke(dp(1), it) }
    }
    private fun roundLogo() = ImageView(this).apply {
        setImageResource(com.v2ray.ang.R.drawable.delta_icon)
        scaleType = ImageView.ScaleType.FIT_CENTER
        background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Color.WHITE) }
        clipToOutline = true
        contentDescription = "Delta VPN"
    }
    private fun column() = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    private fun centered(t: String, size: Int, color: Int, bold: Boolean = false) =
        label(t,size,color,bold).apply { gravity = Gravity.CENTER }
    private fun put(parent: LinearLayout, view: View, top: Int = 0, width: Int = -1, height: Int = -2, alignment: Int = Gravity.NO_GRAVITY) {
        parent.addView(view, LinearLayout.LayoutParams(width,height).apply { topMargin = dp(top); gravity = alignment })
    }
    private fun gb(bytes: Long): String = String.format(Locale.US, "%.3f", bytes.coerceAtLeast(0) / 1073741824.0).trimEnd('0').trimEnd('.')
    private fun testServers(quick:Boolean=false) {
        if (pingRequest != null || busy || transitioning || account==null || (running && quick) || (!running && repo.servers.isEmpty())) return
        if(running){
            maybeTestActivePing(force=true)
            return
        }
        cancelUsagePoll()
        val id = java.util.UUID.randomUUID().toString()
        quickMode=quick
        val targets=repo.servers.distinct()
        pingTargets=targets.toSet()
        pingProgressAt=android.os.SystemClock.elapsedRealtime()
        pingRequest=id;clearPingHistory();render(pingBatchStatus())
        // Explicit GUIDs only: never allow upstream test cleanup/sorting to modify the catalog.
        MessageHelper.sendMsg2TestService(this, TestServiceMessage(AppConfig.MSG_MEASURE_CONFIG_START, "", targets), id)
        watchPingBatch(id)
    }
    private fun resetActivePing(){
        runningGuid=null
        activePingRequest=null;activePingGuid=null;activeLiveDelay=null
        activePingFailed=false;nextActivePingAt=0L;activePingMeasuredAt=0L
    }
    private fun maybeTestActivePing(force:Boolean=false){
        val guid=runningGuid ?: return
        if(!newsForeground||!ready||!stateKnown||!running||transitioning||busy||account?.canConnect!=true||activePingRequest!=null)return
        val now=SystemClock.elapsedRealtime()
        if(!force && now<nextActivePingAt)return
        val id=java.util.UUID.randomUUID().toString()
        activePingRequest=id;activePingGuid=guid
        nextActivePingAt=now+10000L
        render()
        MessageHelper.sendMsg2ServiceForResult(this,AppConfig.MSG_MEASURE_DELAY,id){handled->
            if(!handled)finishActivePing(id,-1L)
        }
        // Never allow an old request to overwrite a newer connection's result.
        timer.postDelayed({finishActivePing(id,-1L)},45000L)
    }
    private fun finishActivePing(id:String,value:Long){
        if(activePingRequest!=id)return
        val guid=activePingGuid
        activePingRequest=null;activePingGuid=null
        if(!running||transitioning||guid==null||guid!=runningGuid)return
        if(value>=0L){
            activeLiveDelay=value
            activePingMeasuredAt=SystemClock.elapsedRealtime()
            activePingFailed=false
        }else{
            // A failed HTTP probe does not imply the connected tunnel stopped.
            // Keep the last successful sample instead of overwriting it with -1.
            activePingFailed=true
        }
        nextActivePingAt=SystemClock.elapsedRealtime()+(if(value>=0L)10000L else 5000L)
        render()
    }
    private fun updateActivePingLabel(){
        if(!::activePingLabel.isInitialized)return
        val guid=runningGuid
        val show=running&&!transitioning&&guid!=null
        activePingLabel.visibility=if(show)View.VISIBLE else View.GONE
        if(!show||guid==null)return
        val name=MmkvManager.decodeServerConfig(guid)?.remarks?.takeIf{it.isNotBlank()}?:tr("سرور فعال","Active server")
        val live=activeLiveDelay
        val fresh=live!=null&&!activePingFailed&&SystemClock.elapsedRealtime()-activePingMeasuredAt<=15000L
        val previous=(live?:delays[guid])?.takeIf{it>=0L}
        val value=when{
            fresh -> tr("پینگ: $live ms","Ping: $live ms")
            previous!=null -> tr("آخرین پینگ: $previous ms • تست مجدد","Last ping: $previous ms • retesting")
            activePingFailed -> tr("دسترسی تأیید نشد؛ تست مجدد","Internet unverified; retrying")
            else -> tr("در حال اندازه‌گیری پینگ…","Measuring ping…")
        }
        activePingLabel.text="$name • $value"
        if(phase==Phase.IDLE){
            statePill.text=when{
                fresh->tr("✓ متصل شد","✓ Connected")
                activePingFailed->tr("تونل فعال • اینترنت نامشخص","Tunnel active • internet unverified")
                else->tr("تونل فعال • در حال بررسی اینترنت","Tunnel active • checking internet")
            }
            status.text=if(fresh)tr("دسترسی اینترنت تأیید شد","Internet verified") else tr("دسترسی اینترنت در حال بررسی است","Checking internet access")
        }
    }
    private fun pingBatchStatus():String {
        val done=pingTargets.count{it in delays}
        val total=pingTargets.size
        return if(quickMode)tr("در حال یافتن سریع‌ترین سرور: $done/$total","Finding fastest server: $done/$total")
        else tr("تست پینگ: $done/$total","Ping test: $done/$total")
    }
    private fun watchPingBatch(id:String){
        timer.postDelayed({
            if(pingRequest==id){
                if(android.os.SystemClock.elapsedRealtime()-pingProgressAt < pingIdleLimitMs){
                    watchPingBatch(id)
                }else{
                    pingRequest=null;quickMode=false
                    catalogPingExpiresAt=SystemClock.elapsedRealtime()+15000L
                    MessageHelper.sendMsg2TestService(this,TestServiceMessage(AppConfig.MSG_MEASURE_CONFIG_CANCEL))
                    if(phase==Phase.QUICK)endAttempt(true,tr("سرویس تست پاسخ نمی‌دهد.","Test service stopped responding."))
                    else render(tr("تست ناتمام؛ سرویس پاسخ نمی‌دهد.","Test incomplete; service stopped responding."))
                }
            }
        },5000L)
    }
    private fun finishQuick(){
        quickMode=false
        val best=delays.entries.filter{it.value>=0L&&it.key in repo.servers}.minByOrNull{it.value}
        if(phase!=Phase.QUICK)return
        if(best==null||account?.canConnect!=true||(account?.remainingSeconds()?:0)<=0){endAttempt(true,tr("هیچ سرور قابل اتصال پیدا نشد.","No reachable server found."));return}
        MmkvManager.setSelectServer(best.key)
        serverSection.visibility=View.GONE
        startTunnel()
    }
    private fun label(t: String, size: Int, color: Int, bold: Boolean = false) = TextView(this).apply {
        text = t; textSize = size.toFloat(); setTextColor(color)
        if (bold) setTypeface(typeface, Typeface.BOLD)
    }
    private fun add(v: View, top: Int = 0) {
        root.addView(v, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(top) })
    }
    private fun button(t: String, color: Int = blue, action: () -> Unit) = Button(this).apply {
        text = t; textSize = 15f; isAllCaps = false; setTextColor(fg)
        background = shape(color); minHeight = dp(50); setOnClickListener { action() }
    }
    private fun render(message: String? = null) {
        val hasSub = running || account != null
        if(!hasSub)hideDrawer()
        startup.visibility = if (starting) View.VISIBLE else View.GONE
        root.gravity = if (starting) Gravity.CENTER_VERTICAL else Gravity.TOP
        login.visibility = if (!starting && !hasSub) View.VISIBLE else View.GONE
        dashboard.visibility = if (!starting && hasSub) View.VISIBLE else View.GONE
        if (starting) startupStatus.text = if (busy) tr("در حال ورود خودکار…","Signing in automatically…") else tr("در حال آماده‌سازی…","Preparing…")
        message?.let { status.text = it; loginStatus.text = it }
        if (!transitioning && message == null && pingRequest==null && phase==Phase.IDLE) status.text = if(running)tr("اتصال برقرار است","Connected") else tr("برای اتصال لمس کنید","Tap to connect")
        val pending=attempting()
        val recovering=recoveryPending()||retryAt>0L
        val blocked=lockdown()==true&&!running&&!pending
        val failed=phase==Phase.FAILED||blocked
        val accent=when{running->Color.parseColor("#40F5A0");failed->Color.parseColor("#FF506C");else->Color.parseColor("#39DFFF")}
        statePill.text=when{running&&activePingFailed->tr("تونل فعال • اینترنت نامشخص","Tunnel active • internet unverified");running&&activeLiveDelay==null->tr("تونل فعال • در حال بررسی اینترنت","Tunnel active • checking internet");running->tr("✓ متصل شد","✓ Connected");phase==Phase.SWITCH->tr("آماده‌سازی VPN","Preparing VPN");phase==Phase.VERIFY->tr("در حال تأیید اعتبار","Validating subscription");phase==Phase.QUICK->tr("در حال یافتن سرور","Finding server");phase==Phase.START->tr("در حال اتصال به دلتا","Connecting to Delta");blocked->tr("🛡 کیل سوئیچ فعال","🛡 Kill switch active");failed->tr("! اتصال ناموفق","! Connection failed");else->tr("قطع اتصال","Disconnected")}
        statePill.background=shape(Color.argb(45,Color.red(accent),Color.green(accent),Color.blue(accent)),24,accent)
        statePill.setTextColor(accent);statePill.setShadowLayer(dp(3).toFloat(),0f,0f,accent)
        if(phase==Phase.FAILED)status.text=failure
        if(recovering&&!pending)status.text=tr("در حال بازیابی اتصال؛ برای لغو دایره را لمس کنید.","Recovering connection; tap to cancel.")
        else if(blocked&&phase!=Phase.FAILED)status.text=tr("برای اتصال مجدد دایره را لمس کنید.","Tap to reconnect.")
        updateSecurity()
        updateTraffic()
        connect.setConnectionState(running,pending||transitioning,failed,phase==Phase.VERIFY)
        updateConnectionTimer()
        updateActivePingLabel()
        // The central power control is the sole connect/cancel/disconnect/retry action.
        connect.contentDescription=when{
            pending||recovering->tr("لغو درخواست اتصال","Cancel connection request")
            running->tr("قطع اتصال","Disconnect")
            failed->tr("تلاش مجدد","Retry connection")
            else->tr("اتصال","Connect")
        }
        connect.isEnabled=pending||recoveryPending()||retryAt>0L||(ready&&stateKnown&&!permissionPending&&!drain&&!busy&&!transitioning&&(pingRequest==null||running)&&(running||account?.canConnect==true||(account!=null&&usageStale)))
        connect.alpha=if(connect.isEnabled||(account!=null&&(busy||transitioning||pingRequest!=null)))1f else 0.55f
        status.setTextColor(if(failed)red else if(running)green else muted)
        val editable=ready&&stateKnown&&!permissionPending&&!drain&&!pending&&!busy&&!transitioning&&!running&&pingRequest==null
        val loginEditable = !busy && !running && !transitioning
        importButton.isEnabled = loginEditable; input.isEnabled = loginEditable; password.isEnabled = loginEditable
        clearButton.isEnabled = ready && stateKnown && !busy && !transitioning && !pending && !recovering && pingRequest==null && account!=null
        quickButton.isEnabled=editable && (account?.canConnect==true || (account!=null && usageStale))
        accountName.text=tr("نام کاربری: ","Username: ")+(account?.username?:"—")
        syncNewsIdentity()
        if(account==null)appUpdate=null
        renderAppUpdate()
        loginSpinner.visibility=if(manualLogin)View.VISIBLE else View.GONE
        importButton.text=if(manualLogin)"" else tr("ورود به حساب","Sign in")
        if(manualLogin){importButton.animate().scaleX(0.97f).scaleY(0.97f).setDuration(160).start()}
        else {importButton.animate().scaleX(1f).scaleY(1f).setDuration(180).start()}
        pingButton.isEnabled = ready && stateKnown && !busy && !transitioning && pingRequest==null && activePingRequest==null && account!=null && (if(running)runningGuid!=null else repo.servers.isNotEmpty())
        pingButton.text = if (pingRequest != null) tr("تست ${pingTargets.count{it in delays}}/${pingTargets.size}","Test ${pingTargets.count{it in delays}}/${pingTargets.size}") else if(activePingRequest!=null)tr("در حال تست…","Testing…") else tr("📶 تست پینگ","📶 Ping")

        updateUsage()
        updateExpiry()

        quickButton.alpha=if(quickButton.isEnabled)1f else 0.55f
        pingButton.alpha=if(pingButton.isEnabled)1f else 0.55f
        serverPicker.text=tr("🌐 سرورهای قابل اتصال","🌐 Available servers")+if(serverSection.visibility==View.VISIBLE)"  ▴" else "  ▾"
        servers.removeAllViews()
        val selected = if(running)runningGuid else MmkvManager.getSelectServer()
        val visibleServers=(repo.servers+if(running)listOfNotNull(runningGuid) else emptyList()).distinct()
        val best=if(running)null else repo.servers.filter{(delays[it]?:-1L)>=0L&&MmkvManager.decodeServerConfig(it)!=null}
            .minByOrNull{delays[it]?:Long.MAX_VALUE}
        visibleServers.forEach { id ->
            val profile = MmkvManager.decodeServerConfig(id) ?: return@forEach
            val chosen = selected == id
            val latency = if(running && id==runningGuid)
                (activeLiveDelay?:delays[id])?.takeIf{it>=0L}
            else delays[id]
            val color = when {
                latency == null -> Color.parseColor("#899AB8")
                latency < 0L -> Color.parseColor("#FF506C")
                latency < 100L -> Color.parseColor("#00E88F")
                latency < 200L -> Color.parseColor("#FFD34E")
                latency < 300L -> Color.parseColor("#FF9A42")
                else -> Color.parseColor("#FF506C")
            }
            val row=LinearLayout(this).apply {
                orientation=LinearLayout.HORIZONTAL;layoutDirection=View.LAYOUT_DIRECTION_LTR
                gravity=Gravity.CENTER_VERTICAL;minimumHeight=dp(58)
                setPadding(dp(10),dp(10),dp(10),dp(10))
                background=if(chosen)serverGradient("#174DAB","#102B61",18,"#20DFFF",2)
                    else serverGradient("#273751","#161F36",18,"#394A69")
            }
            val radio=FrameLayout(this).apply {
                background=GradientDrawable().apply {
                    shape=GradientDrawable.OVAL
                    setColor(if(chosen)Color.parseColor("#1766D1") else Color.TRANSPARENT)
                    setStroke(dp(2),Color.parseColor(if(chosen)"#73E8FF" else "#A4B5D1"))
                }
                importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }
            if(chosen)radio.addView(View(this).apply{
                background=GradientDrawable().apply{shape=GradientDrawable.OVAL;setColor(Color.WHITE)}
            },FrameLayout.LayoutParams(dp(8),dp(8),Gravity.CENTER))
            row.addView(radio,LinearLayout.LayoutParams(dp(20),dp(20)).apply{rightMargin=dp(8)})
            val name=profile.remarks.ifBlank{tr("سرور","Server")}
            val flag=serverFlag(name)
            if(flag.isNotEmpty())row.addView(centered(flag,19,Color.WHITE),LinearLayout.LayoutParams(dp(25),-2).apply{rightMargin=dp(5)})
            row.addView(label(name,14,Color.parseColor("#F5F7FF"),true).apply{
                maxLines=2;ellipsize=android.text.TextUtils.TruncateAt.END
                textDirection=View.TEXT_DIRECTION_FIRST_STRONG;gravity=Gravity.LEFT or Gravity.CENTER_VERTICAL
            },LinearLayout.LayoutParams(0,-2,1f))
            row.addView(View(this).apply{setBackgroundColor(Color.parseColor("#51698D"))},
                LinearLayout.LayoutParams(dp(1),dp(24)).apply{leftMargin=dp(5);rightMargin=dp(7)})
            val pingText=when {
                running && id==runningGuid && latency!=null && (activeLiveDelay==null||activePingFailed||SystemClock.elapsedRealtime()-activePingMeasuredAt>15000L) -> "~$latency ms"
                latency!=null && latency>=0L -> "$latency ms"
                running && id==runningGuid && activePingFailed -> tr("نامشخص","Unknown")
                running && id==runningGuid -> "…"
                latency!=null -> tr("تست ناموفق","Test failed")
                id in pingTargets && pingRequest!=null -> "…"
                id in pingTargets -> tr("ناتمام","Incomplete")
                else -> "—"
            }
            row.addView(label(pingText,12,color,true).apply{
                textDirection=View.TEXT_DIRECTION_LTR;maxLines=1;gravity=Gravity.RIGHT or Gravity.CENTER_VERTICAL
            },LinearLayout.LayoutParams(-2,-2))
            val bars=LinearLayout(this).apply{orientation=LinearLayout.HORIZONTAL;gravity=Gravity.BOTTOM;importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO}
            val level=when{latency==null||latency<0L->0;latency<100L->4;latency<200L->3;latency<300L->2;else->1}
            for(i in 0..3)bars.addView(View(this).apply {
                background=shape(if(i<level)color else Color.parseColor("#43536D"),2)
            },LinearLayout.LayoutParams(dp(3),dp(6+i*4)).apply{if(i>0)leftMargin=dp(2)})
            row.addView(bars,LinearLayout.LayoutParams(-2,dp(18)).apply{leftMargin=dp(7)})
            row.addView(centered(if(id==best)"👑" else "›",17,Color.parseColor(if(id==best)"#FFD34E" else "#A4B5D1")),LinearLayout.LayoutParams(dp(22),-2).apply{leftMargin=dp(3)})
            row.contentDescription=name+", "+pingText+(if(chosen)", "+tr("انتخاب شده","Selected") else "")+(if(id==best)", "+tr("بهترین پینگ","Best ping") else "")
            row.setOnClickListener { if (editable) { MmkvManager.setSelectServer(id); render(tr("سرور انتخاب شد.","Server selected.")) } }
            row.isClickable=editable;row.isFocusable=editable
            put(servers,row,8)
        }
    }

    private fun serverGradient(top:String,bottom:String,radius:Int,stroke:String,width:Int=1)=
        GradientDrawable(GradientDrawable.Orientation.TL_BR,intArrayOf(Color.parseColor(top),Color.parseColor(bottom))).apply {
            cornerRadius=dp(radius).toFloat();setStroke(dp(width),Color.parseColor(stroke))
        }

    private fun serverFlag(name:String):String {
        // Preserve flags supplied by the catalog; infer only from recognizable location names.
        var offset=0
        while(offset<name.length){
            val cp=Character.codePointAt(name,offset)
            if(cp in 0x1F1E6..0x1F1FF)return ""
            offset+=Character.charCount(cp)
        }
        val n=name.lowercase(Locale.ROOT)
        return when {
            listOf("آلمان","المان","germany","frankfurt","deutschland").any{n.contains(it)}->"🇩🇪"
            listOf("فنلاند","finland","helsinki").any{n.contains(it)}->"🇫🇮"
            listOf("هلند","netherlands","amsterdam").any{n.contains(it)}->"🇳🇱"
            listOf("فرانسه","france","paris").any{n.contains(it)}->"🇫🇷"
            listOf("انگلستان","بریتانیا","united kingdom","london").any{n.contains(it)}->"🇬🇧"
            listOf("آمریکا","امریکا","united states").any{n.contains(it)}->"🇺🇸"
            listOf("ترکیه","turkey","istanbul","türkiye").any{n.contains(it)}->"🇹🇷"
            listOf("سوئد","sweden","stockholm").any{n.contains(it)}->"🇸🇪"
            listOf("سوئیس","switzerland","zurich").any{n.contains(it)}->"🇨🇭"
            listOf("کانادا","canada","toronto").any{n.contains(it)}->"🇨🇦"
            listOf("ایران","iran").any{n.contains(it)}->"🇮🇷"
            else->"🌐"
        }
    }
    private fun clearNews(){
        newsGeneration++;newsLoading=false;newsToken=null;newsFeed=null;newsLastPoll=0L;floatingShown.clear()
        val inbox=newsDialog;newsDialog=null;inbox?.dismiss()
        val floating=floatingDialog;floatingDialog=null;floating?.dismiss()
        if(::newsBadge.isInitialized)newsBadge.visibility=View.GONE
    }
    private fun syncNewsIdentity(){
        val token=account?.token
        if(token!=newsToken){
            clearNews()
            newsToken=token
            if(token!=null)refreshNews(true)
        }
        if(::newsBell.isInitialized)newsBell.isEnabled=token!=null
    }
    private fun updateNewsBadge(){
        if(!::newsBadge.isInitialized)return
        val n=newsFeed?.unread?:0
        newsBadge.visibility=if(n>0)View.VISIBLE else View.GONE
        newsBadge.text=if(n>99)"99+" else n.toString()
        if(n>0)newsBadge.bringToFront()
        newsBell.contentDescription=tr("اطلاع‌رسانی، $n خوانده نشده","Announcements, $n unread")
    }
    private fun refreshNews(force:Boolean=false){
        val token=account?.token?:return
        if(!newsForeground||newsLoading||newsToken!=token)return
        val now=android.os.SystemClock.elapsedRealtime()
        if(!force&&now-newsLastPoll<30000L)return
        newsLoading=true;newsLastPoll=now
        val generation=newsGeneration
        lifecycleScope.launch {
            val result=withContext(Dispatchers.IO){runCatching{accountApi.news(token)}}
            if(generation!=newsGeneration||account?.token!=token)return@launch
            newsLoading=false
            result.onSuccess{feed->newsFeed=feed;updateNewsBadge();maybeShowFloating()}
        }
    }
    private fun newsDate(t:Long):String = java.text.SimpleDateFormat("yyyy/MM/dd  HH:mm",Locale.US).apply{
        timeZone=java.util.TimeZone.getTimeZone("Asia/Tehran")
    }.format(java.util.Date(t*1000L))
    private fun openNewsLink(item:DeltaNewsItem){
        if(item.url.isBlank())return
        // Only explicit user taps open validated HTTPS links. No APK auto-install.
        runCatching{startActivity(Intent(Intent.ACTION_VIEW,Uri.parse(item.url)))}
            .onFailure{Toast.makeText(this,tr("باز کردن لینک ناموفق بود.","Unable to open link."),Toast.LENGTH_SHORT).show()}
    }
    private fun newsCard(title:String,subtitle:String?=null):Pair<Dialog,LinearLayout>{
        val d=Dialog(this)
        val content=column().apply {
            layoutDirection=if(english)View.LAYOUT_DIRECTION_LTR else View.LAYOUT_DIRECTION_RTL
            background=shape(panel,24,Color.parseColor("#344A6D"))
            setPadding(dp(20),dp(20),dp(20),dp(18))
        }
        put(content,centered(title,20,fg,true))
        if(subtitle!=null)put(content,centered(subtitle,12,muted),8)
        d.setContentView(content)
        d.setCanceledOnTouchOutside(false)
        return d to content
    }
    private fun displayNewsDialog(d:Dialog){
        if(isFinishing||isDestroyed)return
        d.show()
        d.window?.apply{
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setLayout(minOf(dp(430),(resources.displayMetrics.widthPixels-dp(32)).coerceAtLeast(dp(240))),-2)
            setGravity(Gravity.CENTER)
            addFlags(android.view.WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            setDimAmount(0.68f)
        }
    }
    private fun newsBody(parent:LinearLayout,body:String){
        val scroll=ScrollView(this).apply { isFillViewport=false; overScrollMode=View.OVER_SCROLL_IF_CONTENT_SCROLLS }
        val text=label(body,15,fg).apply{
            gravity=Gravity.START;setLineSpacing(dp(5).toFloat(),1.05f);setTextIsSelectable(true)
            setPadding(dp(14),dp(12),dp(14),dp(12));background=shape(navy,16)
        }
        scroll.addView(text)
        val max=(resources.displayMetrics.heightPixels*0.40).toInt().coerceAtLeast(dp(120))
        text.measure(View.MeasureSpec.makeMeasureSpec((resources.displayMetrics.widthPixels-dp(84)).coerceAtLeast(dp(160)),View.MeasureSpec.AT_MOST),View.MeasureSpec.makeMeasureSpec(0,View.MeasureSpec.UNSPECIFIED))
        put(parent,scroll,16,-1,minOf(max,text.measuredHeight.coerceAtLeast(dp(72))))
    }
    private fun acknowledgeNews(item:DeltaNewsItem,floating:Boolean,onDone:(Boolean)->Unit){
        val token=account?.token?:return
        // Invalidate an in-flight poll so an older response cannot restore an unread badge.
        newsGeneration++;val requestGeneration=newsGeneration;newsLoading=true
        lifecycleScope.launch {
            val result=withContext(Dispatchers.IO){runCatching{accountApi.acknowledgeNews(token,item.id,floating)}}
            if(requestGeneration!=newsGeneration||account?.token!=token)return@launch
            newsLoading=false
            result.onSuccess{newsFeed=it;updateNewsBadge()}
            if(result.isFailure)Toast.makeText(this@MainActivity,tr("ثبت وضعیت خبر ناموفق بود؛ دوباره تلاش کنید.","Could not save announcement status. Try again."),Toast.LENGTH_SHORT).show()
            onDone(result.isSuccess)
        }
    }
    private fun showNewsInbox(){
        val token=account?.token?:return
        if(newsDialog?.isShowing==true||floatingDialog?.isShowing==true)return
        val (d,content)=newsCard(tr("🔔 اطلاع‌رسانی","🔔 Announcements"),tr("آخرین خبرهای دلتا","Latest Delta news"))
        newsDialog=d
        val scroll=ScrollView(this)
        val items=column()
        scroll.addView(items)
        put(content,scroll,16,-1,minOf(dp(440),(resources.displayMetrics.heightPixels*0.50).toInt()))
        val close=button(tr("بستن","Close"),navy){d.dismiss()}
        put(content,close,14)
        d.setOnDismissListener{if(newsDialog===d){newsDialog=null;maybeShowFloating()}}
        fun renderPage(feed:DeltaNewsFeed,append:Boolean){
            if(!d.isShowing||account?.token!=token)return
            if(!append)items.removeAllViews()
            if(feed.news.isEmpty()&&!append)put(items,centered(tr("هنوز خبری منتشر نشده است.","No announcements yet."),15,muted),12)
            for(item in feed.news){
                val preview=item.body.replace(Regex("\\s+")," ").take(96)
                val row=column().apply{
                    background=shape(navy,14,if(item.read)null else blue)
                    setPadding(dp(14),dp(12),dp(14),dp(12))
                    isClickable=true;isFocusable=true
                    setOnClickListener{
                        // Dismiss without allowing a pending floating news to obscure the detail.
                        newsDialog=null;d.dismiss();showNewsDetail(item)
                    }
                }
                put(row,label((if(item.read)"" else "●  ")+preview,15,fg,!item.read))
                put(row,label(newsDate(item.created),11,muted),6)
                put(items,row,8)
            }
            if(feed.nextBefore>0){
                lateinit var more:Button
                more=button(tr("خبرهای قدیمی‌تر","Older announcements"),navy){
                    more.isEnabled=false
                    lifecycleScope.launch{
                        val page=withContext(Dispatchers.IO){runCatching{accountApi.news(token,feed.nextBefore)}}
                        if(!d.isShowing||account?.token!=token)return@launch
                        page.onSuccess{items.removeView(more);renderPage(it,true)}.onFailure{more.isEnabled=true;Toast.makeText(this@MainActivity,tr("دریافت خبر ناموفق بود.","Could not load news."),Toast.LENGTH_SHORT).show()}
                    }
                }
                put(items,more,12)
            }
        }
        displayNewsDialog(d)
        newsFeed?.let{renderPage(it,false)}?:put(items,centered(tr("در حال دریافت خبرها…","Loading announcements…"),14,muted),12)
        val listGeneration=newsGeneration
        lifecycleScope.launch{
            val result=withContext(Dispatchers.IO){runCatching{accountApi.news(token)}}
            if(!d.isShowing||account?.token!=token||listGeneration!=newsGeneration)return@launch
            result.onSuccess{if(!newsLoading){newsFeed=it;updateNewsBadge()};renderPage(it,false)}.onFailure{
                if(newsFeed==null){items.removeAllViews();put(items,centered(tr("دریافت خبر ناموفق بود؛ دوباره باز کنید.","Could not load announcements. Reopen to retry."),14,muted),12)}
            }
        }
    }
    private fun showNewsDetail(item:DeltaNewsItem){
        val (d,content)=newsCard(tr("🔔 خبر دلتا","🔔 Delta news"),newsDate(item.created))
        newsDialog=d
        newsBody(content,item.body)
        if(item.url.isNotBlank())put(content,button(item.buttonLabel.ifBlank{tr("باز کردن لینک","Open link")},blue){openNewsLink(item)},16)
        put(content,button(tr("بازگشت به خبرها","Back to announcements"),navy){newsDialog=null;d.dismiss();showNewsInbox()},12)
        d.setOnDismissListener{if(newsDialog===d){newsDialog=null;maybeShowFloating()}}
        displayNewsDialog(d)
        if(!item.read)acknowledgeNews(item,false){}
    }
    private fun maybeShowFloating(){
        val item=newsFeed?.floating?:return
        if(!newsForeground||account==null||isFinishing||isDestroyed||newsDialog?.isShowing==true||floatingDialog?.isShowing==true||item.id in floatingShown)return
        floatingShown.add(item.id)
        val (d,content)=newsCard(tr("📢 اطلاعیه دلتا","📢 Delta announcement"),tr("خبر جدید","New announcement"))
        floatingDialog=d
        newsBody(content,item.body)
        if(item.url.isNotBlank())put(content,button(item.buttonLabel.ifBlank{tr("باز کردن لینک","Open link")},blue){openNewsLink(item)},16)
        lateinit var never:Button
        never=button(tr("دیگر نمایش نده","Don't show again"),navy){
            never.isEnabled=false
            acknowledgeNews(item,true){ok->if(ok)d.dismiss() else never.isEnabled=true}
        }
        put(content,never,12)
        put(content,button(tr("بستن","Close"),panel){d.dismiss()},6)
        d.setOnDismissListener{if(floatingDialog===d){floatingDialog=null}}
        displayNewsDialog(d)
    }
    private fun updateUsage(){
        val current=account
        usageText.text = current?.let { "${gb(it.remainingBytes)} / ${gb(it.limitBytes)} GB" } ?: "—"
        usageDetail.text = current?.let { tr("مصرف: ${gb(it.usedBytes)} GB","Used: ${gb(it.usedBytes)} GB") } ?: tr("مصرف: نامشخص","Usage: unknown")
        usageText.setTextColor(if(usageStale) muted else fg)
        usageBar.visibility = if (current == null) View.GONE else View.VISIBLE
        usageBar.progress = current?.let { (it.remainingBytes.toDouble()/it.limitBytes*1000).toInt().coerceIn(0,1000) } ?: 0


    }
    private fun updateExpiry() {
        val a = account
        val left = a?.remainingSeconds() ?: 0
        expiry.text = when {
            a == null -> tr("اعتبار: اعلام نشده","Validity: unknown")
            left == 0L -> tr("اعتبار به پایان رسیده","Subscription expired")
            else -> tr("${left/86400} روز و ${left%86400/3600} ساعت و ${left%3600/60} دقیقه و ${left%60} ثانیه","${left/86400}d ${left%86400/3600}h ${left%3600/60}m ${left%60}s")
        }
        expiry.setTextColor(if (a == null) muted else if (left == 0L) red else green)
    }
    private fun updateConnectionTimer(){
        if(!::connectionTimer.isInitialized)return
        val show=running && connectedSince>0L && !transitioning
        connectionTimer.visibility=if(show)View.VISIBLE else View.GONE
        if(!show)return
        val seconds=(SystemClock.elapsedRealtime()-connectedSince).coerceAtLeast(0L)/1000L
        val value=String.format(Locale.US,"%02d:%02d:%02d",seconds/3600,(seconds/60)%60,seconds%60)
        if(connectionTimeText.text.toString()!=value)connectionTimeText.text=value
    }
    private val expiryTick = object : Runnable {
        override fun run() {
            if (isDestroyed) return
            updateConnectionTimer()
            updateExpiry()
            updateUsage()
            updateTraffic()
            val a = account
            if(a!=null&&a.remainingSeconds()==0L){
                if(attempting())endAttempt(true,tr("اعتبار اشتراک پایان یافته است.","Subscription expired."))
                else if(running)LauncherManager.stopService(this@MainActivity)
            }
            val now = android.os.SystemClock.elapsedRealtime()
            if(newsForeground&&now-lastSecurityRefresh>=3000L){
                lastSecurityRefresh=now;updateSecurity()
                if(securityDialog?.isShowing==true)refreshSecurityState()
                if(!running&&!attempting()&&!drain&&recoveryPending())queryState()
                if(ready&&stateKnown&&account==null&&starting&&!busy&&!recoveryPending()&&!restoreAttempted)maybeRestore()
            }
            if(newsForeground&&retryAt>0L&&now>=retryAt&&!running&&!attempting()&&!busy&&!drain&&!recoveryPending()){
                retryAt=0L
                if(security.autoRecovery()&&!security.paused())validateAccount(true)
            }
            if(catalogPingExpiresAt>0L&&now>=catalogPingExpiresAt&&pingRequest==null&&!attempting()){
                clearPingHistory();pingTargets=emptySet();render()
            }
            if(newsForeground&&running){updateActivePingLabel();maybeTestActivePing()}
            if(newsForeground&&account!=null&&now-newsLastPoll>=30000L)refreshNews()
            if(newsForeground&&account!=null&&drawer.visibility==View.VISIBLE)refreshAppUpdate()
            if (restoreRetryAt>0L && now>=restoreRetryAt && newsForeground && !busy && ready && stateKnown && account==null) maybeRestore(true)
            if (ready && stateKnown && account != null && !recoveryPending() && !attempting() && !drain && !busy && !transitioning && pingRequest==null && usagePoll?.isActive!=true && now-lastPoll>=30000L) {
                lastPoll=now
                pollUsage()
            }
            timer.postDelayed(this,1000)
        }
    }
    private fun maybeRestore(force: Boolean = false) {
        if (!ready || !stateKnown || busy || account != null || recoveryPending() || (restoreAttempted && !force)) return
        restoreAttempted = true
        restoreRetryAt=0L
        val token = sessionStore.read()
        if (token == null) {
            starting = false
            render(if (running) tr("اتصال برقرار است","Connected") else tr("نام کاربری و رمز عبور را وارد کنید.","Enter username and password."))
            return
        }
        starting = true
        busy = true; render(tr("در حال ورود خودکار…","Signing in automatically…"))
        val wasRunning = running
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) { runCatching {
                val a = accountApi.session(token, stableDeviceId())
                a to (wasRunning || tryImport(a))
            } }
            busy = false
            starting = false
            result.onSuccess { (a, imported) ->
                account=a; catalogPending=!imported; usageStale=false
                if (!a.canConnect && running) LauncherManager.stopService(this@MainActivity)
                render(if (!a.canConnect) tr("اشتراک فعال قابل اتصال نیست.","Subscription cannot connect.") else if(!imported) catalogRetryMessage() else tr("به دلتا خوش آمدید","Welcome to Delta"))
            }.onFailure {
                if (it is DeltaApiException && it.sessionRevoked) {
                    invalidateSession()
                } else {
                    // A valid saved login survives temporary panel/API/import errors.
                    starting=true; restoreRetryAt=SystemClock.elapsedRealtime()+15000L
                    render(); startupStatus.text=tr("در حال تلاش مجدد برای دریافت اشتراک…","Retrying subscription retrieval…")
                }
            }
        }
    }
    private fun pingFingerprint(guid:String):String? = runCatching {
        val profile=MmkvManager.decodeServerConfig(guid) ?: return@runCatching null
        val raw=MmkvManager.decodeServerRaw(guid)
        if(profile.configType==com.v2ray.ang.enums.EConfigType.CUSTOM && raw.isNullOrEmpty())return@runCatching null
        val identity=com.google.gson.Gson().toJson(profile.duplicateIdentity())
        val digest=java.security.MessageDigest.getInstance("SHA-256")
        digest.update(identity.toByteArray(Charsets.UTF_8))
        digest.update(0.toByte())
        digest.update(raw.orEmpty().toByteArray(Charsets.UTF_8))
        digest.digest().joinToString(""){"%02x".format(it.toInt() and 255)}
    }.getOrNull()
    private fun recordPing(guid:String,value:Long){
        delays[guid]=value
        pingFingerprint(guid)?.let{pingFingerprints[guid]=it}?:pingFingerprints.remove(guid)
    }
    private fun clearPingHistory(){
        delays.clear();pingFingerprints.clear();catalogPingExpiresAt=0L
    }
    private fun prunePingHistory(){
        // Exact connection identity, not server name: preserve good measurements
        // across a regenerated GUID while invalidating a changed configuration.
        val old=delays.toMap()
        val oldFingerprints=pingFingerprints.toMap()
        val byIdentity=old.entries.filter{it.value>=0L && oldFingerprints[it.key]!=null}
            .groupBy{oldFingerprints[it.key]!!}
        val expires=catalogPingExpiresAt
        clearPingHistory()
        catalogPingExpiresAt=expires
        val current=repo.servers.toSet()
        for(guid in current){
            val key=pingFingerprint(guid)?:continue
            val previous=if(oldFingerprints[guid]==key)old[guid] else byIdentity[key]?.singleOrNull()?.value
            if(previous!=null){delays[guid]=previous;pingFingerprints[guid]=key}
        }
        pingTargets=pingTargets.intersect(current)
    }
    private fun catalogRetryMessage()=tr("دریافت سرورها موقتاً ناموفق است؛ دوباره تلاش کنید.","Server list temporarily unavailable. Try again.")
    private fun invalidateSession(){
        security.pause(true);retryAt=0L
        account?.let{DeltaRefreshCursor(it.token).clear()}
        account=null; sessionStore.clear(); catalogPending=false; restoreRetryAt=0L; usageStale=false
        cancelUsagePoll()
        if(running) LauncherManager.stopService(this@MainActivity) else clearCatalog()
        clearPingHistory();pingTargets=emptySet();resetActivePing()
        render(tr("نشست لغو شده یا منقضی شده است؛ دوباره وارد شوید.","Session revoked or expired. Sign in again."))
    }
    private fun tryImport(a: DeltaAccount):Boolean = synchronized(catalogLock) {
        // Do not replace a previously good catalog with a partial/empty active response.
        if(a.canConnect && (!a.configsReady || a.configs.isEmpty()))return@synchronized false
        runCatching {
            repo.refresh(if (a.canConnect) a.configs else emptyList())
            DeltaRefreshCursor(a.token).applied(a,true)
            true
        }.getOrDefault(false)
    }
    private fun signIn() {
        if (busy || running || transitioning) return
        if (!ready) { render(tr("موتور اتصال هنوز آماده نیست؛ دوباره تلاش کنید.","VPN engine is not ready. Try again.")); return }
        if (!stateKnown) { render(tr("در حال بررسی وضعیت سرویس…","Checking VPN service…")); queryState(); return }
        if (sessionStore.read() != null && input.text.isBlank() && password.text.isBlank()) { maybeRestore(true); return }
        val name = input.text.toString().trim()
        val secret = password.text.toString()
        if (name.isBlank() || secret.isBlank()) { render(tr("نام کاربری و رمز عبور را وارد کنید.","Enter username and password.")); return }
        password.text.clear()
        manualLogin=true;busy = true; render(tr("در حال ورود…","Signing in…"))
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) { runCatching {
                clearCatalog()
                val a = accountApi.login(name, secret, deviceId(), (android.os.Build.MANUFACTURER+" "+android.os.Build.MODEL).take(25), legacyDeviceId())
                try { sessionStore.save(a.token) } catch (e: Exception) { runCatching { accountApi.logout(a.token) }; throw e }
                a to tryImport(a)
            } }
            busy = false;manualLogin=false
            result.onSuccess { (a, imported) ->
                account=a; catalogPending=!imported; usageStale=false; clearPingHistory();pingTargets=emptySet(); input.text.clear()
                render(if (!imported) catalogRetryMessage() else if (repo.servers.isEmpty()) tr("کانفیگ اختصاصی فعال در دسترس نیست.","No active dedicated server available.") else tr("به دلتا خوش آمدید","Welcome to Delta"))
            }
                .onFailure { account = null; render(when {
                    it is DeltaApiException && it.status==409 && it.reason=="device_limit" -> tr("ظرفیت دستگاه‌ها تکمیل است. از ربات دلتا، /buy ← سرویس‌های من ← دستگاه‌های متصل، فقط دستگاه قبلی را خارج کنید و دوباره وارد شوید.","Device limit reached. In the Delta bot, open /buy → My services → Devices, remove the old device, and sign in again.")
                    it is DeltaApiException && it.status==409 && it.reason=="dedicated_required" -> tr("حساب هنوز آماده اتصال نیست؛ با پشتیبانی تماس بگیرید.","Account not ready; contact support.")
                    it is DeltaApiException && it.status==409 -> tr("ظرفیت دستگاه‌ها تکمیل است یا حساب آماده نیست؛ دستگاه‌ها را از ربات بررسی کنید.","Device limit reached or account unavailable. Check devices in the bot.")
                    it is DeltaApiException && it.status==401 -> tr("نام کاربری یا رمز عبور معتبر نیست یا حساب غیرفعال است.","Invalid credentials or inactive account.")
                    it is DeltaApiException && it.status==429 -> tr("تعداد تلاش‌های ورود زیاد است؛ بعداً دوباره امتحان کنید.","Too many sign-in attempts; try again later.")
                    else -> tr("ورود یا دریافت اشتراک ناموفق بود؛ حساب و تنظیمات سرور را بررسی کنید.","Sign-in or subscription loading failed. Check account and server settings.")
                }) }
        }
    }
    private fun pollUsage() {
        val previous=account ?: return
        if (busy || transitioning || pingRequest!=null || usagePoll?.isActive==true) return
        val wasRunning=running
        val needsCatalog=catalogPending || !previous.canConnect || repo.servers.isEmpty()
        // Background I/O does not own the foreground busy flag.
        usagePoll=lifecycleScope.launch {
            val result=withContext(Dispatchers.IO) { runCatching {
                val current=accountApi.status(previous.token)
                currentCoroutineContext().ensureActive()
                if(!wasRunning&&current.canConnect&&(needsCatalog || DeltaRefreshCursor(previous.token).due(current))){
                    val loaded=runCatching { accountApi.session(previous.token, stableDeviceId()) }
                    val failure=loaded.exceptionOrNull()
                    if(failure is DeltaApiException && failure.sessionRevoked)throw failure
                    currentCoroutineContext().ensureActive()
                    val updated=loaded.getOrNull()
                    if(updated==null) current to false else {
                        val job=currentCoroutineContext()[Job]
                        val imported=synchronized(catalogLock){
                            job?.ensureActive()
                            tryImport(updated)
                        }
                        updated to imported
                    }
                }else current to null
            } }
            currentCoroutineContext().ensureActive()
            if(account?.token!=previous.token || busy || transitioning || running!=wasRunning || pingRequest!=null)return@launch
            result.onSuccess { (updated, imported) ->
                account=updated;usageStale=false
                if(imported!=null){
                    catalogPending=!imported
                    if(!wasRunning&&imported)prunePingHistory()
                }
                if (!updated.canConnect && running) LauncherManager.stopService(this@MainActivity)
                render(if (!updated.canConnect) tr("حجم یا اعتبار یا دسترسی اشتراک به پایان رسیده است.","Subscription data, validity or access has ended.") else if(imported==false) catalogRetryMessage() else null)
            }.onFailure {
                if (it is DeltaApiException && it.sessionRevoked) invalidateSession()
                else { usageStale=true; render() }
            }
        }
    }
    private fun validateAccount(connectAfter:Boolean,quickAfter:Boolean=false){
        if(!connectAfter&&!quickAfter){pollUsage();return}
        if(account==null||busy||transitioning||running||attempting()||permissionPending||drain||recoveryPending()||pingRequest!=null)return
        retryAt=0L
        cancelUsagePoll();attemptId++;wantQuick=quickAfter;phase=Phase.SWITCH;failure="";stateQueryGeneration++
        render(tr("در حال بررسی مجوز VPN و اتصال قبلی…","Checking VPN permission and previous connection…"))
        try{
            val request=VpnService.prepare(this)
            if(request==null)verifyAttempt(attemptId)else{
                permissionPending=true
                render(tr("درخواست تعویض VPN؛ پیام اندروید را تأیید کنید.","Approve Android VPN replacement request."))
                permission.launch(request)
            }
        }catch(_:Exception){permissionPending=false;endAttempt(true,tr("تعویض VPN ممکن نیست؛ تنظیمات VPN دائمی را بررسی کنید.","VPN replacement unavailable; check always-on VPN."))}
    }
    private fun verifyAttempt(id:Long){
        val previous=account?:return endAttempt(true,tr("حساب در دسترس نیست.","Account unavailable."))
        if(id!=attemptId||phase!=Phase.SWITCH)return
        phase=Phase.VERIFY;busy=true
        render(tr("در حال تأیید اعتبار اشتراک…","Validating subscription…"))
        val api=DeltaAccountApi();attemptApi=api
        attemptJob=lifecycleScope.launch{
            val result=withContext(Dispatchers.IO){runCatching{
                kotlinx.coroutines.delay(500)
                currentCoroutineContext().ensureActive()
                val updated=api.session(previous.token,stableDeviceId())
                currentCoroutineContext().ensureActive()
                val job=currentCoroutineContext()[Job]
                val imported=synchronized(catalogLock){job?.ensureActive();tryImport(updated)}
                updated to imported
            }}
            currentCoroutineContext().ensureActive()
            if(id!=attemptId||phase!=Phase.VERIFY||account?.token!=previous.token)return@launch
            attemptApi=null;attemptJob=null;busy=false
            result.onSuccess{(updated,imported)->
                account=updated;catalogPending=!imported;usageStale=false
                if(!updated.canConnect||updated.remainingSeconds()<=0L){endAttempt(true,tr("حجم یا اعتبار اشتراک کافی نیست.","Subscription expired or exhausted."));return@onSuccess}
                if(!imported||!repo.canConnect()){endAttempt(true,catalogRetryMessage());return@onSuccess}
                prunePingHistory()
                if(wantQuick){phase=Phase.QUICK;testServers(true)}else startTunnel()
            }.onFailure{
                if(it is DeltaApiException&&it.sessionRevoked){phase=Phase.IDLE;invalidateSession()}
                else{catalogPending=true;usageStale=true;endAttempt(true,tr("تأیید اعتبار ناموفق بود؛ اینترنت و تنظیمات VPN دائمی را بررسی کنید.","Verification failed; check internet and always-on VPN settings."))}
            }
        }
    }
    private fun stopPendingService(){
        LauncherManager.stopService(this)
        runCatching{stopService(Intent(this,com.v2ray.ang.service.CoreVpnService::class.java))}
    }
    private fun endAttempt(failed:Boolean,message:String){
        val wasStarting=phase==Phase.START
        if(!failed){security.pause(true);retryAt=0L;retryCount=0}
        attemptId++;attemptJob?.cancel();attemptJob=null;attemptApi?.cancelPending();attemptApi=null
        if(phase==Phase.VERIFY)busy=false
        if(phase==Phase.QUICK&&pingRequest!=null){
            pingRequest=null;quickMode=false
            MessageHelper.sendMsg2TestService(this,TestServiceMessage(AppConfig.MSG_MEASURE_CONFIG_CANCEL))
        }
        timer.removeCallbacks(timeout);transitioning=false
        phase=if(failed)Phase.FAILED else Phase.IDLE
        failure=if(failed)message else ""
        if(wasStarting){
            drain=true;stateQueryGeneration++;stopPendingService()
            timer.postDelayed({
                stopPendingService()
                timer.postDelayed({drain=false;queryState();render(message)},500)
            },1200)
        }
        if(failed&&retryCount>0&&!security.paused())scheduleRecovery()
        render(message)
    }
    private fun signOut() {
        if (busy || running || transitioning || pingRequest != null) return
        security.pause(true);retryAt=0L
        cancelUsagePoll()
        val previous = account
        previous?.let{DeltaRefreshCursor(it.token).clear()}
        account = null; sessionStore.clear(); catalogPending=false; restoreRetryAt=0L; usageStale=false; clearCatalog(); clearPingHistory();pingTargets=emptySet(); resetActivePing(); input.text.clear(); password.text.clear();hideDrawer();serverSection.visibility=View.GONE
        render(tr("از حساب خارج شدید.","Signed out."))
        if (previous != null) lifecycleScope.launch(Dispatchers.IO) { runCatching { accountApi.logout(previous.token) } }
    }
    private fun toggle() {
        if(attempting()){endAttempt(false,tr("درخواست اتصال لغو شد.","Connection cancelled."));return}
        if(recoveryPending()||retryAt>0L){
            security.pause(true);retryAt=0L;retryCount=0;stopPendingService()
            render(tr("بازیابی اتصال لغو شد.","Recovery cancelled."));return
        }
        if(permissionPending||drain||busy||transitioning||(pingRequest!=null&&!running))return
        cancelUsagePoll()
        if (running) {
            security.pause(true);retryAt=0L;retryCount=0
            resetActivePing()
            clearPingHistory();pingTargets=emptySet()
            transitioning = true; render(tr("در حال قطع اتصال…","Disconnecting…"))
            LauncherManager.stopService(this); timer.postDelayed(timeout, 15000)
        } else if (account != null) {
            validateAccount(true)
        }
    }
    private fun startTunnel() {
        if(!attempting())return
        if(account?.canConnect!=true||(account?.remainingSeconds()?:0)<=0||!repo.canConnect()){endAttempt(true,tr("اشتراک یا سرور قابل اتصال نیست.","Subscription or server unavailable."));return}
        if(runCatching{VpnService.prepare(this)==null}.getOrDefault(false).not()){endAttempt(true,tr("مجوز VPN تغییر کرده است؛ دوباره تلاش کنید.","VPN permission changed; retry."));return}
        cancelUsagePoll()
        MmkvManager.encodeSettings(AppConfig.PREF_MODE,AppConfig.VPN)
        security.pause(false)
        phase=Phase.START;transitioning=true;render(tr("در حال برقراری اتصال…","Connecting…"))
        if(!LauncherManager.startServiceFromToggle(this,account?.deadlineElapsed?:0L,account?.token.orEmpty()))endAttempt(true,tr("شروع سرویس ناموفق بود.","VPN service could not start."))
        else timer.postDelayed(timeout,20000)
    }
}


/** Animated abstract mesh: drifting vertices, traveling light pulses and luminous links. */
private class DeltaMotionView(context:Context):View(context){
    var active=false
    private val paint=Paint(Paint.ANTI_ALIAS_FLAG)
    private val cols=6
    private val rows=10
    private val xs=FloatArray(cols*rows)
    private val ys=FloatArray(cols*rows)
    private val base=Color.rgb(11,15,34)
    override fun onDraw(canvas:Canvas){
        super.onDraw(canvas)
        if(width<=0||height<=0)return
        canvas.drawColor(base)
        val enabled=android.os.Build.VERSION.SDK_INT<26||ValueAnimator.areAnimatorsEnabled()
        val t=if(enabled)android.os.SystemClock.elapsedRealtime()/1000.0 else 0.0
        val w=width.toFloat();val h=height.toFloat()
        val unit=minOf(w/cols,h/rows)
        for(i in 0..1){
            val phase=t*0.22+i*3.1
            val cx=w*(0.5f+0.28f*kotlin.math.sin(phase).toFloat())
            val cy=h*(0.35f+i*0.3f)
            paint.shader=RadialGradient(cx,cy,maxOf(w,h)*0.63f, intArrayOf(if(i==0)0x504239B8 else 0x403478F6,0x000B0F22),null,Shader.TileMode.CLAMP)
            canvas.drawRect(0f,0f,w,h,paint)
        }
        paint.shader=null
        for(r in 0 until rows)for(c in 0 until cols){
            val i=r*cols+c
            xs[i]=(c+0.5f+(if(r%2==0)0.12f else -0.12f))*w/cols+unit*0.22f*kotlin.math.sin(t*0.57+i*1.73).toFloat()
            ys[i]=(r+0.5f)*h/rows+unit*0.24f*kotlin.math.cos(t*0.43+i*2.19).toFloat()
        }
        fun edge(a:Int,b:Int){
            paint.color=0x465A70EF;paint.strokeWidth=resources.displayMetrics.density*0.8f
            canvas.drawLine(xs[a],ys[a],xs[b],ys[b],paint)
            if((a*7+b)%5==0){
                val f=((t*0.23+a*0.137)%1.0).toFloat()
                val x=xs[a]+(xs[b]-xs[a])*f;val y=ys[a]+(ys[b]-ys[a])*f
                paint.color=0xBB94B8FF.toInt();canvas.drawCircle(x,y,unit*0.025f,paint)
            }
        }
        for(r in 0 until rows)for(c in 0 until cols){
            val a=r*cols+c
            if(c+1<cols)edge(a,a+1)
            if(r+1<rows){edge(a,a+cols);if(c+1<cols)edge(a,a+cols+1)}
        }
        for(i in xs.indices){
            val pulse=(0.5+0.5*kotlin.math.sin(t*1.7+i*2.4)).toFloat()
            val radius=unit*(0.055f+0.10f*pulse)
            paint.shader=RadialGradient(xs[i],ys[i],radius,intArrayOf(0x997D94FF.toInt(),0x007D94FF),null,Shader.TileMode.CLAMP)
            canvas.drawCircle(xs[i],ys[i],radius,paint)
            paint.shader=null;paint.color=Color.argb((110+130*pulse).toInt(),161,185,255)
            canvas.drawCircle(xs[i],ys[i],unit*(0.018f+0.013f*pulse),paint)
        }
        if(active&&enabled&&isShown)postInvalidateDelayed(33)
    }
}


/** Draw a real tintable shield instead of an OEM-colored emoji or question-mark badge. */
private class DeltaShieldView(context:Context):View(context){
    var state:Boolean?=null
        set(value){field=value;invalidate()}
    private val paint=Paint(Paint.ANTI_ALIAS_FLAG)
    private val outline=android.graphics.Path().apply{
        moveTo(16f,3f);lineTo(27f,7.5f);lineTo(26.4f,16f)
        quadTo(25.5f,23.5f,16f,29f);quadTo(6.5f,23.5f,5.6f,16f)
        lineTo(5f,7.5f);close()
    }
    override fun onDraw(canvas:Canvas){
        super.onDraw(canvas)
        val scale=minOf(width,height)/32f
        if(scale<=0f)return
        canvas.save()
        canvas.translate((width-32f*scale)/2f,(height-32f*scale)/2f)
        canvas.scale(scale,scale)
        paint.color=if(state==true)Color.parseColor("#35E8A0") else Color.parseColor("#8192AD")
        paint.style=Paint.Style.STROKE;paint.strokeWidth=2.6f
        paint.strokeCap=Paint.Cap.ROUND;paint.strokeJoin=Paint.Join.ROUND
        canvas.drawPath(outline,paint)
        if(state==true){
            canvas.drawLine(11f,15.5f,14.6f,19f,paint)
            canvas.drawLine(14.6f,19f,21f,12f,paint)
        }else if(state==false)canvas.drawLine(12f,16f,20f,16f,paint)
        else {paint.style=Paint.Style.FILL;canvas.drawCircle(16f,16f,1.7f,paint)}
        canvas.restore()
    }
}
