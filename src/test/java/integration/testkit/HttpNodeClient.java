package integration.testkit;

import io.vertx.core.Vertx;
import io.vertx.core.buffer.Buffer;
import io.vertx.core.json.JsonObject;
import io.vertx.ext.web.client.HttpResponse;
import io.vertx.ext.web.client.WebClient;

// simula un client HTTP minimale
public final class HttpNodeClient {

    private final WebClient webClient;

    public HttpNodeClient(Vertx vertx) {
        this.webClient = WebClient.create(vertx);
    }

    public HttpResponse<Buffer> post(int port, String path, JsonObject body) throws Exception {
        return Await.await(webClient.post(port, "localhost", path).sendJsonObject(body));
    }
}