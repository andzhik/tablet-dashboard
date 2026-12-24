package dev.tabletdashboard

import android.content.Context
import android.os.Build
import java.security.KeyStore
import java.security.cert.CertificateFactory
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManagerFactory

/** [Context.getColor] needs Android 6. */
@Suppress("DEPRECATION")
fun Context.colorOf(id: Int): Int =
    if (Build.VERSION.SDK_INT >= 23) getColor(id) else resources.getColor(id)

object Compat {
    /**
     * Android 7 reads the bundled roots from network_security_config.xml. Older versions ignore
     * that file, so there the same roots are added to the system ones by hand.
     */
    fun trustBundledRoots(context: Context) {
        if (Build.VERSION.SDK_INT >= 24) return
        val system = KeyStore.getInstance("AndroidCAStore").apply { load(null) }
        val roots = KeyStore.getInstance(KeyStore.getDefaultType()).apply { load(null) }
        for (alias in system.aliases()) roots.setCertificateEntry(alias, system.getCertificate(alias))
        val factory = CertificateFactory.getInstance("X.509")
        for (id in listOf(R.raw.isrg_root_x1, R.raw.isrg_root_x2)) {
            val certificate = context.resources.openRawResource(id).use(factory::generateCertificate)
            roots.setCertificateEntry("bundled-$id", certificate)
        }
        val trust = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(roots) }
        val tls = SSLContext.getInstance("TLS").apply { init(null, trust.trustManagers, null) }
        HttpsURLConnection.setDefaultSSLSocketFactory(tls.socketFactory)
    }
}
