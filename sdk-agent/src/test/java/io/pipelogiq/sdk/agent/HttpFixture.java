package io.pipelogiq.sdk.agent;

import com.fasterxml.jackson.databind.JsonNode;
import com.sun.net.httpserver.*;
import io.pipelogiq.sdk.core.Json;
import java.net.*;
import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Function;

final class HttpFixture implements AutoCloseable {
  record Request(String path, Map<String, List<String>> headers, String raw, JsonNode body) {}

  record Response(int status, String body, Map<String, String> headers) {
    Response(int status, String body) { this(status, body, Map.of()); }
  }

  final HttpServer server;
  final List<Request> requests = new CopyOnWriteArrayList<>();
  volatile Function<Request, Response> respond;

  HttpFixture(Function<Request, Response> respond) throws Exception {
    this.respond = respond;
    server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    server.createContext(
        "/",
        exchange -> {
          String raw =
              new String(
                  exchange.getRequestBody().readAllBytes(),
                  java.nio.charset.StandardCharsets.UTF_8);
          JsonNode body = raw.isBlank() ? Json.object() : Json.parse(raw);
          Request request =
              new Request(
                  exchange.getRequestURI().toString(),
                  new TreeMap<>(exchange.getRequestHeaders()),
                  raw,
                  body);
          requests.add(request);
          Response response = this.respond.apply(request);
          byte[] bytes = response.body.getBytes(java.nio.charset.StandardCharsets.UTF_8);
          exchange.getResponseHeaders().set("Content-Type", "application/json");
          response.headers.forEach((name, value) -> exchange.getResponseHeaders().set(name, value));
          exchange.sendResponseHeaders(response.status, bytes.length);
          exchange.getResponseBody().write(bytes);
          exchange.close();
        });
    server.start();
  }

  String url() {
    return "http://127.0.0.1:" + server.getAddress().getPort();
  }

  public void close() {
    server.stop(0);
  }

  static Response json(Object value) {
    return new Response(200, Json.write(value));
  }
}
