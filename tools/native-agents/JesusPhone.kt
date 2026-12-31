package com.t3tools.t3code.preview

import android.app.ActivityOptions
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.SystemClock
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
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Response
import org.json.JSONException
import org.json.JSONObject

private const val ASSISTANT = "org.jesusos.assistant"
private const val AUTHORITY = "$ASSISTANT.mobile"

internal class PhoneSession(val url: String, val id: String, val pin: String, val cookie: String) {
  val origin = url.toHttpUrl()
  fun matches(cert: X509Certificate): Boolean =
    MessageDigest.getInstance("SHA-256").digest(cert.encoded)
      .joinToString("") { "%02x".format(it) } == pin
}

// Literal RFC 1918 addresses only. A name could resolve to a public address.
internal fun isPrivateIpv4(host: String): Boolean {
  val parts = host.split('.')
  if (parts.size != 4 || parts.any { !Regex("0|[1-9][0-9]{0,2}").matches(it) }) return false
  val octets = parts.map(String::toInt)
  if (octets.any { it > 255 }) return false
  return octets[0] == 10 || (octets[0] == 172 && octets[1] in 16..31) ||
    (octets[0] == 192 && octets[1] == 168)
}

// jesusd checks its 48-hour bearer on open and renews it after 12 hours. Reopen
// on demand, including after sleep, without interrupting an established socket.
internal class PhoneSessions(private val elapsedMs: () -> Long) {
  @Volatile var current: PhoneSession? = null
    private set
  private var openedAt = 0L

  @Synchronized fun acquire(load: () -> PhoneSession): PhoneSession {
    val now = elapsedMs()
    current?.let { if (now - openedAt < 12 * 60 * 60 * 1000L) return it }
    current = null
    return load().also {
      openedAt = now
      current = it
    }
  }

  @Synchronized private fun invalidate(session: PhoneSession) {
    // Reopening can return the same cookie and pin. Compare the acquisition itself.
    if (current === session) current = null
  }

  private fun rejected(response: Response): Boolean {
    if (response.code == 401 || response.code == 403) return true
    // T3 reports a revoked bearer as a successful, signed-out session probe.
    if (response.code != 200 || response.request.url.encodedPath != "/api/auth/session") return false
    return try {
      JSONObject(response.peekBody(64 * 1024L).string()).opt("authenticated") == false
    } catch (_: JSONException) {
      false
    }
  }

  // An application interceptor sees the HTTP response to a WebSocket upgrade too.
  fun intercept(chain: Interceptor.Chain, load: () -> PhoneSession): Response {
    val request = chain.request()
    val url = request.url
    if (!url.host.startsWith("127.")) {
      if (!url.isHttps && !isPrivateIpv4(url.host)) throw IOException("HTTP needs a private IP address")
      return chain.proceed(request)
    }
    val session = acquire(load)
    if (!url.isHttps || session.origin.host != url.host || session.origin.port != url.port ||
      url.username.isNotEmpty() || url.password.isNotEmpty()) throw IOException("Invalid phone address")
    val local = request.newBuilder().removeHeader("Authorization")
      .header("Cookie", session.cookie).header("Origin", session.url.dropLast(1)).build()
    var response: Response? = null
    try {
      response = chain.proceed(local)
      if (!rejected(response)) return response
    } catch (_: IOException) {
      // A daemon restart rotates the leaf and cookie.
    }
    response?.close()
    // Let the supervisor reconnect on a transport failure. Never replay, expose
    // a credential-bearing response, or mark this platform environment unpaired.
    invalidate(session)
    throw IOException("Phone disconnected")
  }
}

// The native socket client and fetch share this transport. Only the signed Assistant
// supplies a destination. A private CA trusted for linked hosts cannot stand in for it.
internal object PhoneTransport {
  private val sessions = PhoneSessions { SystemClock.elapsedRealtime() }

  private fun load(app: Context): PhoneSession {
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
      return PhoneSession(url, data.getString("environmentId")!!, pin, cookie)
    } catch (_: Exception) {
      throw IOException("Phone session unavailable")
    }
  }

  fun registration(app: Context): WritableMap {
    val session = sessions.acquire { load(app) }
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
        val session = sessions.current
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
          val session = sessions.current
          if (host.startsWith("127.")) {
            session != null && host == session.origin.host && session.matches(leaf)
          } else {
            session?.matches(leaf) != true && verify.verify(host, connection)
          }
        }
        .proxy(Proxy.NO_PROXY)
        .followRedirects(false)
        .addInterceptor { chain -> sessions.intercept(chain) { load(app) } }.build()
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
