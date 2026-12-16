package com.emailawesome.sdk;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.Executors;

/** JDK HttpServer stub on an ephemeral loopback port, with scripted replies and request capture. */
final class StubServer implements AutoCloseable {

  /** A scripted reply. {@code drop} closes the connection without answering (IOException on the client). */
  static final class Reply {
    final int status;
    final String body;
    final Map<String, String> headers = new LinkedHashMap<>();
    boolean drop;
    long delayMillis;

    Reply(int status, String body) {
      this.status = status;
      this.body = body;
    }

    static Reply json(int status, String body) {
      return new Reply(status, body).header("Content-Type", "application/json");
    }

    static Reply text(int status, String body) {
      return new Reply(status, body).header("Content-Type", "text/plain");
    }

    static Reply dropConnection() {
      final Reply r = new Reply(0, "");
      r.drop = true;
      return r;
    }

    Reply header(String name, String value) {
      headers.put(name, value);
      return this;
    }

    Reply delay(long millis) {
      this.delayMillis = millis;
      return this;
    }
  }

  /** A captured request. Header names are lower-cased. */
  static final class Captured {
    final String method;
    final String path;
    final Map<String, String> headers;
    final String body;

    Captured(String method, String path, Map<String, String> headers, String body) {
      this.method = method;
      this.path = path;
      this.headers = headers;
      this.body = body;
    }
  }

  private final HttpServer server;
  private final ConcurrentLinkedQueue<Reply> script = new ConcurrentLinkedQueue<>();
  private final List<Captured> captured = Collections.synchronizedList(new ArrayList<>());
  private volatile Reply fallback = Reply.json(200, "{}");

  StubServer() {
    try {
      server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
    } catch (IOException e) {
      throw new IllegalStateException(e);
    }
    server.setExecutor(Executors.newFixedThreadPool(16));
    server.createContext("/", this::handle);
    server.start();
  }

  String baseUrl() {
    return "http://127.0.0.1:" + server.getAddress().getPort();
  }

  /** Replies consumed one per request, in order; afterwards the fallback applies. */
  StubServer enqueue(Reply... replies) {
    for (final Reply r : replies) {
      script.add(r);
    }
    return this;
  }

  StubServer fallback(Reply reply) {
    this.fallback = reply;
    return this;
  }

  List<Captured> requests() {
    synchronized (captured) {
      return new ArrayList<>(captured);
    }
  }

  int requestCount() {
    return captured.size();
  }

  private void handle(HttpExchange ex) throws IOException {
    final Map<String, String> headers = new LinkedHashMap<>();
    ex.getRequestHeaders()
        .forEach((k, v) -> headers.put(k.toLowerCase(java.util.Locale.ROOT), String.join(",", v)));
    final String body;
    try (InputStream in = ex.getRequestBody()) {
      body = new String(in.readAllBytes(), StandardCharsets.UTF_8);
    }
    captured.add(
        new Captured(ex.getRequestMethod(), ex.getRequestURI().toString(), headers, body));
    Reply reply = script.poll();
    if (reply == null) {
      reply = fallback;
    }
    if (reply.delayMillis > 0) {
      try {
        Thread.sleep(reply.delayMillis);
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
      }
    }
    if (reply.drop) {
      ex.close();
      return;
    }
    final byte[] bytes = reply.body.getBytes(StandardCharsets.UTF_8);
    reply.headers.forEach((k, v) -> ex.getResponseHeaders().add(k, v));
    ex.sendResponseHeaders(reply.status, bytes.length == 0 ? -1 : bytes.length);
    if (bytes.length > 0) {
      ex.getResponseBody().write(bytes);
    }
    ex.close();
  }

  @Override
  public void close() {
    server.stop(0);
    ((java.util.concurrent.ExecutorService) server.getExecutor()).shutdownNow();
  }
}
