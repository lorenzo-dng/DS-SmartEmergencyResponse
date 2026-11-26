package system.testkit;

import io.vertx.core.json.JsonObject;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;

// client HTTP del nodo, usato dalla GUI
public final class HttpNodeClient {

    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(10);
    private final HttpClient http = HttpClient.newHttpClient();

    // verifica se il nodo risponde OK all'endpoint di salute
    public boolean isHealthy(int port) {
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/health")).timeout(REQUEST_TIMEOUT).GET().build();
        try {
            return http.send(request, HttpResponse.BodyHandlers.ofString()).statusCode() == 200;
        } catch (IOException e) {
            return false;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    // segnala una nuova emergenza al nodo in ascolto sulla porta indicata
    public HttpResponse<String> postEmergency(int port, JsonObject report) throws IOException, InterruptedException {
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/emergencies"))
                .timeout(REQUEST_TIMEOUT) // imposta una scadenza: se il serve non invia una risposta entro questo tempo, viene lanciata un'eccezione
                .header("content-type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(report.encode()))
                .build();
        return http.send(request, HttpResponse.BodyHandlers.ofString());
    }
}