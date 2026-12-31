package com.t3tools.t3code.preview

import java.io.IOException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okhttp3.WebSocket
import okhttp3.WebSocketListener

// Host test. The last interceptor always terminates the chain before the network.
fun main() {
  val origin = "https://127.1.2.3:12345"
  val renew = TimeUnit.HOURS.toMillis(12)
  var now = 0L
  var opens = 0
  var attempts = 0
  val sessions = PhoneSessions { now }
  fun load(): PhoneSession {
    opens++
    return PhoneSession("$origin/", "local", "fake-pin", "__Host-jesusd=fixture")
  }

  var code = 200
  var body = """{"authenticated":true}"""
  var beforeResponse: () -> Unit = {}
  val client = OkHttpClient.Builder()
    .addInterceptor { sessions.intercept(it, ::load) }
    .addInterceptor { chain ->
      attempts++
      val request = chain.request()
      if (!request.url.host.startsWith("127.")) {
        check(request.header("Authorization") == "linked" && request.header("Cookie") == null)
      } else {
        check(request.header("Cookie") == "__Host-jesusd=fixture")
        check(request.header("Authorization") == null && request.header("Origin") == origin)
        if (request.url.encodedPath == "/ws") check(request.header("Upgrade") == "websocket")
      }
      beforeResponse()
      Response.Builder().request(request).code(code).message("fixture")
        .protocol(Protocol.HTTP_1_1).body(body.toResponseBody()).build()
    }.build()

  fun request(url: String = "$origin/api/auth/session") =
    Request.Builder().url(url).header("Authorization", "linked").build()
  fun fetch(url: String = "$origin/api/auth/session") {
    client.newCall(request(url)).execute().use {
      check(it.code == code && checkNotNull(it.body).string() == body)
    }
  }
  fun rejected(url: String = "$origin/api/auth/session") {
    val previous = attempts
    val failure = runCatching { fetch(url) }.exceptionOrNull()
    check(failure is IOException && failure.message == "Phone disconnected" && failure.cause == null)
    check(attempts == previous + 1)
  }

  fetch()
  now = renew - 1
  fetch()
  check(opens == 1)
  now++
  fetch()
  check(opens == 2)
  val invalidOrigins = listOf(
    "http://127.1.2.3:12345", "https://127.1.2.3:12346",
    "https://127.2.2.2:12345", "https://user@127.1.2.3:12345",
  )
  for (url in invalidOrigins) {
    check(runCatching { fetch(url) }.exceptionOrNull() is IOException)
  }
  check(attempts == 3)
  code = 401
  fetch("https://linked.invalid/")
  code = 200
  for (host in listOf("10.0.0.1", "172.16.0.1", "172.31.255.254", "192.168.1.2:3773")) {
    fetch("http://$host/")
    fetch("ws://$host/ws")
  }
  val beforeDenied = attempts
  for (host in listOf(
    "linked.invalid", "8.8.8.8", "9.255.255.255", "11.0.0.1", "172.15.0.1", "172.32.0.1", "192.167.1.1",
    "192.169.1.1", "100.64.0.1", "169.254.1.1", "0.0.0.0", "10.0.0.1.example.com", "192.168.1.2.nip.io",
    "localhost", "[::1]", "[fd00::1]", "10.0.0.1@8.8.8.8",
  )) {
    for (scheme in listOf("http", "ws")) {
      check(runCatching { fetch("$scheme://$host/") }.exceptionOrNull()?.message == "HTTP needs a private IP address")
    }
  }
  check(attempts == beforeDenied)
  for (host in listOf("", "10", "10.1", "10.0.0", "10.0.0.256", "010.0.0.1", "10.0.0.1.", "10.0.0.+1", "0x0a.0.0.1")) {
    check(!isPrivateIpv4(host))
  }
  code = 503
  fetch()
  code = 200
  body = """{"authenticated":false}"""
  fetch("$origin/other")
  check(opens == 2 && sessions.current != null)

  // An unavailable provider must not silently extend an expired session.
  now += renew
  check(runCatching { sessions.acquire { throw IOException() } }.isFailure)
  check(sessions.current == null)
  sessions.acquire(::load)

  for (status in listOf(401, 403, 200)) {
    code = status
    body = """{"authenticated":false}"""
    val prior = opens
    rejected()
    check(sessions.current == null && opens == prior)
    code = 200
    body = """{"authenticated":true}"""
    fetch()
    check(opens == prior + 1)
  }

  // Late failure after another call renewed the same cookie must not evict its replacement.
  beforeResponse = { now += renew; sessions.acquire(::load) }
  code = 403
  rejected()
  check(sessions.current != null)
  beforeResponse = { throw IOException("private failure") }
  rejected()
  check(sessions.current == null)
  beforeResponse = {}
  code = 200
  fetch()

  val failed = CompletableFuture<Boolean>()
  val prior = attempts
  code = 401
  client.newWebSocket(request("$origin/ws"), object : WebSocketListener() {
    override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
      failed.complete(t.message == "Phone disconnected" && response == null)
    }
  })
  try {
    check(failed.get(5, TimeUnit.SECONDS))
    check(attempts == prior + 1 && sessions.current == null)
    code = 200
    fetch()
    check(sessions.current != null)
  } finally {
    client.dispatcher.executorService.shutdown()
  }
  println("Phone session and WebSocket checks passed")
}
