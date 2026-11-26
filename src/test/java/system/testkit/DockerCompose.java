package system.testkit;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

// comandi di docker compose
public final class DockerCompose {

    private static final Duration BUILD_AND_START_TIMEOUT = Duration.ofMinutes(15); // la prima build scarica le dipendenze Maven dentro Docker
    private static final Duration COMMAND_TIMEOUT = Duration.ofMinutes(2);
    private static final String DATABASE_PATH_IN_CONTAINER = "/data/node.db"; // stesso valore di DB_PATH nel docker-compose generato

    // costruisce l'immagine (se serve) e avvia tutti i nodi
    public void up() throws IOException, InterruptedException {
        run(BUILD_AND_START_TIMEOUT, "up", "-d", "--build");
    }

    // esegue un comando docker compose
    private void run(Duration timeout, String... arguments) throws IOException, InterruptedException {
        List<String> command = new ArrayList<>(List.of("docker", "compose"));
        command.addAll(List.of(arguments));
        Process process = new ProcessBuilder(command).inheritIO().start(); // esegue i comandi docker compose
        if (!process.waitFor(timeout.toMillis(), TimeUnit.MILLISECONDS)) { // attende che il comando termini. Se non finisce entro il timeout
            process.destroyForcibly(); // termina il processo docker compose
            throw new IllegalStateException("Timeout (" + timeout + ") running: " + String.join(" ", command)); // lancia un'eccezione
        }
        if (process.exitValue() != 0) { // se il codice di terminazione è diverso da 0
            throw new IllegalStateException("Command failed with exit code " + process.exitValue() + ": " + String.join(" ", command));
        }
    }

    // ferma e rimuove container e volumi, così ogni test riparte da db vuoti
    public void down() throws IOException, InterruptedException {
        run(COMMAND_TIMEOUT, "down", "-v");
    }

    // arresto brusco del container che simula un crash del nodo. Il suo volume (il db) resta
    public void kill(String service) throws IOException, InterruptedException {
        run(COMMAND_TIMEOUT, "kill", service);
    }

    // riavvia un container fermato, con lo stesso volume
    public void start(String service) throws IOException, InterruptedException {
        run(COMMAND_TIMEOUT, "start", service);
    }

    // copia il db del nodo sul computer (funziona anche con il container fermato)
    public void copyDatabase(String service, Path target) throws IOException, InterruptedException {
        run(COMMAND_TIMEOUT, "cp", service + ":" + DATABASE_PATH_IN_CONTAINER, target.toString());
    }
}