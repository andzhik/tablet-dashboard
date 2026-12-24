package dev.tabletdashboard

import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import java.io.IOException

class App : Application() {
    lateinit var dashboard: Dashboard
        private set
    lateinit var admin: AdminServer
        private set

    override fun onCreate() {
        super.onCreate()
        Compat.trustBundledRoots(this)
        dashboard = Dashboard(this)
        dashboard.start()
        admin = AdminServer(AdminServer.PORT, dashboard, page = {
            assets.open("admin.html").bufferedReader().use { it.readText() }
        })
        try {
            admin.start()
        } catch (e: IOException) {
            Log.e(Dashboard.TAG, "Admin panel could not start", e)
        }
    }
}

/** Android 7 and older still let an app open its screen at boot. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED) {
            context.startActivity(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }
}
