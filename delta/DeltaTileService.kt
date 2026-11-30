package com.v2ray.ang.service

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.drawable.Icon
import android.net.VpnService
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.widget.Toast
import androidx.core.content.ContextCompat
import com.v2ray.ang.AppConfig
import com.v2ray.ang.R
import com.v2ray.ang.core.LauncherManager
import com.v2ray.ang.delta.DeltaSecurity
import com.v2ray.ang.delta.DeltaSessionStore
import com.v2ray.ang.helper.MessageHelper
import com.v2ray.ang.ui.main.MainActivity

/** A system-tinted Delta toggle. Never starts an unvalidated upstream tunnel. */
class QSTileService : TileService() {
    private val handler=Handler(Looper.getMainLooper())
    private var listening=false
    private var known=false
    private var connected=false
    private var queryId=""
    private var bootstrapUntil=0L
    private var stoppingUntil=0L
    private fun activity()=MainActivity.tileActivity?.get()?.takeUnless{it.isFinishing||it.isDestroyed}
    private fun pending()=activity()?.tilePending()==true||DeltaSecurity.recovering()||SystemClock.elapsedRealtime()<bootstrapUntil
    private fun stopping()=SystemClock.elapsedRealtime()<stoppingUntil
    private fun fa()=resources.configuration.locales[0].language=="fa"
    private fun tr(persian:String,english:String)=if(fa())persian else english
    private fun message(text:String)=Toast.makeText(this,text,Toast.LENGTH_SHORT).show()

    private fun paint(){
        val tile=qsTile?:return
        tile.icon=Icon.createWithResource(this,R.drawable.delta_stat)
        tile.label="DELTA VPN"
        tile.state=when{
            stopping()->Tile.STATE_UNAVAILABLE
            connected&&known->Tile.STATE_ACTIVE
            !known&&!pending()->Tile.STATE_UNAVAILABLE
            else->Tile.STATE_INACTIVE
        }
        if(Build.VERSION.SDK_INT>=29)tile.subtitle=when{
            stopping()->tr("در حال قطع","Disconnecting")
            connected&&known->tr("متصل","Connected")
            pending()->tr("در حال اتصال","Connecting")
            known->tr("قطع اتصال","Disconnected")
            else->tr("در حال بررسی","Checking")
        }
        tile.updateTile()
    }

    private fun acceptState(value:Boolean){
        known=true;connected=value
        if(value)bootstrapUntil=0L
        if(!value)stoppingUntil=0L
        paint()
    }
    private val receiver=object:BroadcastReceiver(){
        override fun onReceive(context:Context?,intent:Intent?){
            if(!listening||intent==null)return
            when(intent.getIntExtra("key",0)){
                DeltaSecurity.TILE_STATE->if(intent.getStringExtra(MessageHelper.EXTRA_REQUEST_ID)==queryId)
                    acceptState(intent.getStringExtra("content")=="1")
                AppConfig.MSG_STATE_START_SUCCESS,AppConfig.MSG_STATE_RUNNING->{
                    bootstrapUntil=0L;queryId="";acceptState(true)
                }
                AppConfig.MSG_STATE_START_FAILURE,AppConfig.MSG_STATE_STOP_SUCCESS->{
                    bootstrapUntil=0L;queryId="";acceptState(false)
                }
                AppConfig.MSG_STATE_NOT_RUNNING->requestState()
            }
        }
    }
    private fun requestState(){
        if(!listening)return
        val id=java.util.UUID.randomUUID().toString()
        queryId=id
        MessageHelper.sendMsg2ServiceForResult(this,DeltaSecurity.TILE_QUERY,id){handled->
            if(!listening||queryId!=id)return@sendMsg2ServiceForResult
            if(!handled)acceptState(false)
            else paint()
        }
        paint()
    }
    private val poll=object:Runnable{
        override fun run(){
            if(!listening)return
            requestState()
            handler.postDelayed(this,2000L)
        }
    }
    override fun onStartListening(){
        super.onStartListening()
        if(listening)return
        listening=true;known=false;connected=false
        ContextCompat.registerReceiver(this,receiver,IntentFilter(AppConfig.BROADCAST_ACTION_ACTIVITY),ContextCompat.RECEIVER_NOT_EXPORTED)
        poll.run()
    }
    override fun onStopListening(){
        if(listening){listening=false;queryId="";handler.removeCallbacksAndMessages(null);runCatching{unregisterReceiver(receiver)}}
        super.onStopListening()
    }
    override fun onDestroy(){
        if(listening){listening=false;runCatching{unregisterReceiver(receiver)}}
        handler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }
    @Suppress("DEPRECATION")
    private fun openApp(){
        val intent=Intent(this,MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        if(Build.VERSION.SDK_INT>=34){
            startActivityAndCollapse(PendingIntent.getActivity(this,190,intent,PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE))
        }else startActivityAndCollapse(intent)
    }
    override fun onClick(){
        super.onClick()
        if(isLocked){unlockAndRun{toggle()};return}
        toggle()
    }
    private fun toggle(){
        if(stopping())return
        val ui=activity()
        if(known&&connected){
            DeltaSecurity.pause(true)
            stoppingUntil=SystemClock.elapsedRealtime()+15000L
            LauncherManager.stopService(this)
            paint();return
        }
        if(pending()){
            if(ui?.tileCancel()!=true){
                DeltaSecurity.pause(true)
                LauncherManager.stopService(this)
                runCatching{stopService(Intent(this,CoreVpnService::class.java))}
            }
            bootstrapUntil=0L;paint();return
        }
        if(!known){requestState();return}
        // User must first grant Android VPN permission and sign into Delta.
        if(runCatching{VpnService.prepare(this)!=null}.getOrDefault(true)){
            message(tr("ابتدا مجوز VPN را در دلتا تأیید کنید.","Grant VPN permission in Delta first."));openApp();return
        }
        if(ui!=null){
            if(!ui.tileConnect())openApp()
            paint();return
        }
        if(DeltaSessionStore(this).read()==null){
            message(tr("ابتدا وارد حساب دلتا شوید.","Sign in to Delta first."));openApp();return
        }
        // The daemon performs the existing fresh API session, entitlement and
        // catalog checks before establishing the tunnel; no token in the intent.
        DeltaSecurity.pause(false)
        DeltaSecurity.markRecovering(true)
        bootstrapUntil=SystemClock.elapsedRealtime()+6000L
        try{
            ContextCompat.startForegroundService(this,Intent(this,CoreVpnService::class.java).setAction(DeltaSecurity.TILE_CONNECT))
            paint()
        }catch(_:Exception){
            DeltaSecurity.pause(true)
            bootstrapUntil=0L
            message(tr("برای اتصال دلتا را باز کنید.","Open Delta to connect."))
            openApp()
        }
    }
}
