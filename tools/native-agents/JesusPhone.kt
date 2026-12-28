package com.t3tools.t3code.preview

import android.app.ActivityOptions
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.net.Uri
import com.facebook.react.ReactPackage
import com.facebook.react.bridge.*
import com.facebook.react.modules.network.OkHttpClientProvider
import com.facebook.react.uimanager.ViewManager
import java.io.IOException
import java.net.Proxy
import java.net.Socket
import java.security.KeyStore
import java.security.MessageDigest
import java.security.cert.X509Certificate
import java.util.concurrent.Executors
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509ExtendedTrustManager
import javax.net.ssl.SSLEngine
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient

private const val ASSISTANT = "org.jesusos.assistant"
private const val AUTHORITY = "$ASSISTANT.mobile"

// The native socket client and fetch share this transport. Only the signed Assistant
// supplies a destination. A private CA trusted for linked hosts cannot stand in for it.
internal object PhoneTransport {
  private class Session(val url: String, val id: String, val pin: String, val cookie: String) {
    val origin = url.toHttpUrl()
    fun matches(cert: X509Certificate): Boolean =
      MessageDigest.getInstance("SHA-256").digest(cert.encoded)
        .joinToString("") { "%02x".format(it) } == pin
  }

  @Volatile private var current: Session? = null

  @Synchronized private fun acquire(app: Context): Session {
    current?.let { return it }
    try {
      val pm = app.packageManager
      val provider = checkNotNull(pm.resolveContentProvider(AUTHORITY, 0))
      check(provider.packageName == ASSISTANT &&
        provider.applicationInfo.flags and ApplicationInfo.FLAG_SYSTEM != 0 &&
        pm.checkSignatures(app.packageName, ASSISTANT) == PackageManager.SIGNATURE_MATCH)
      val data = checkNotNull(app.contentResolver.call(Uri.parse("content://$AUTHORITY"), "session", null, null))
      val url = data.getString("url")!!
      check(Regex("https://127([.][0-9]{1,3}){3}:[0-9]{4,5}/").matches(url))
      val pin = data.getString("certificateSha256")!!
      check(Regex("[0-9a-f]{64}").matches(pin))
      val cookie = data.getString("cookie")!!.substringBefore(';')
      check(Regex("__Host-jesusd=[0-9a-f]{64}").matches(cookie))
      return Session(url, data.getString("environmentId")!!, pin, cookie).also { current = it }
    } catch (_: Exception) {
      throw IOException("Phone session unavailable")
    }
  }

  fun registration(app: Context): WritableMap {
    val session = acquire(app)
    return Arguments.createMap().apply {
      putString("url", session.url)
      putString("environmentId", session.id)
    }
  }

  fun install(app: Context) {
    val platform = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
      .apply { init(null as KeyStore?) }.trustManagers.filterIsInstance<X509ExtendedTrustManager>().single()
    // Preserve the platform's socket/engine context for per-domain trust anchors.
    val trust = object : X509ExtendedTrustManager() {
      override fun getAcceptedIssuers() = platform.acceptedIssuers
      override fun checkClientTrusted(c: Array<X509Certificate>, a: String) = platform.checkClientTrusted(c, a)
      override fun checkClientTrusted(c: Array<X509Certificate>, a: String, s: Socket) = platform.checkClientTrusted(c, a, s)
      override fun checkClientTrusted(c: Array<X509Certificate>, a: String, e: SSLEngine) = platform.checkClientTrusted(c, a, e)
      override fun checkServerTrusted(c: Array<X509Certificate>, a: String) = platform.checkServerTrusted(c, a)
      override fun checkServerTrusted(c: Array<X509Certificate>, a: String, e: SSLEngine) = platform.checkServerTrusted(c, a, e)
      override fun checkServerTrusted(c: Array<X509Certificate>, a: String, s: Socket) {
        val session = current
        if (session != null && s.inetAddress?.hostAddress == session.origin.host &&
          s.port == session.origin.port && c.isNotEmpty() && session.matches(c[0])) return
        platform.checkServerTrusted(c, a, s)
      }
    }
    val tls = SSLContext.getInstance("TLS").apply { init(null, arrayOf(trust), null) }
    val verify = OkHttpClient().hostnameVerifier
    OkHttpClientProvider.setOkHttpClientFactory {
      OkHttpClientProvider.createClientBuilder()
        .sslSocketFactory(tls.socketFactory, trust)
        .hostnameVerifier { host, connection ->
          val leaf = connection.peerCertificates.first() as X509Certificate
          val session = current
          if (host.startsWith("127.")) {
            session != null && host == session.origin.host && session.matches(leaf)
          } else {
            session?.matches(leaf) != true && verify.verify(host, connection)
          }
        }
        .proxy(Proxy.NO_PROXY)
        .followRedirects(false)
        .addInterceptor { chain ->
          val request = chain.request()
          val url = request.url
          if (!url.host.startsWith("127.")) return@addInterceptor chain.proceed(request)
          val session = acquire(app)
          if (!url.isHttps || session.origin.host != url.host || session.origin.port != url.port ||
            url.username.isNotEmpty() || url.password.isNotEmpty()) throw IOException("Invalid phone address")
          val local = request.newBuilder().removeHeader("Authorization")
            .header("Cookie", session.cookie).header("Origin", session.url.dropLast(1)).build()
          try {
            chain.proceed(local)
          } catch (_: IOException) {
            // A daemon restart rotates the leaf and cookie. The upstream supervisor
            // owns reconnection and replay. Never resubmit a request from here.
            synchronized(this) { if (current === session) current = null }
            throw IOException("Phone disconnected")
          }
        }.build()
    }
  }
}

internal class JesusPhone(private val app: ReactApplicationContext) : ReactContextBaseJavaModule(app) {
  private val worker = Executors.newSingleThreadExecutor()
  override fun getName() = "JesusPhone"
  override fun invalidate() {
    worker.shutdownNow()
    super.invalidate()
  }

  @ReactMethod fun session(promise: Promise) {
    worker.execute {
      try {
        promise.resolve(PhoneTransport.registration(app))
      } catch (_: IOException) {
        promise.reject("unavailable", "Phone session unavailable")
      }
    }
  }

  @ReactMethod fun takeRoute(promise: Promise) {
    app.runOnUiQueueThread {
      val intent = app.currentActivity?.intent
      val environment = intent?.getStringExtra("environmentId")
      val thread = intent?.getStringExtra("threadId")
      if (environment == null || thread == null) {
        promise.resolve(null)
      } else {
        intent.removeExtra("environmentId")
        intent.removeExtra("threadId")
        promise.resolve(Arguments.createMap().apply {
          putString("environmentId", environment)
          putString("threadId", thread)
        })
      }
    }
  }

  @ReactMethod fun history() = launch("HISTORY")
  @ReactMethod fun login() = launch("LOGIN")
  @ReactMethod fun web() = launch("WEB")
  @ReactMethod fun webThread(environment: String, thread: String) = launch("WEB", environment, thread)

  private fun launch(action: String, environment: String? = null, thread: String? = null) {
    app.runOnUiQueueThread {
      val activity = app.currentActivity ?: return@runOnUiQueueThread
      val intent = Intent("$ASSISTANT.$action").setClassName(ASSISTANT, "$ASSISTANT.MobileActivity")
      if (environment != null && thread != null) {
        intent.putExtra("environmentId", environment)
        intent.putExtra("threadId", thread)
      }
      activity.startActivity(intent, ActivityOptions.makeBasic().setShareIdentityEnabled(true).toBundle())
    }
  }
}

internal class PhonePackage : ReactPackage {
  override fun createNativeModules(context: ReactApplicationContext) = listOf(JesusPhone(context))
  override fun createViewManagers(context: ReactApplicationContext) = emptyList<ViewManager<*, *>>()
}
