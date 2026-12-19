package system.testkit;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

public final class DockerCompose {

    private static final Duration BUILD_AND_START_TIMEOUT = Duration.ofMinutes(15);
    private static final Duration COMMAND_TIMEOUT = Duration.ofMinutes(2);
    private static final String DATABASE_PATH_IN_CONTAINER = "/data/node.db";

    public void up() throws IOException, InterruptedException {
        run(BUILD_AND_START_TIMEOUT, "up", "-d", "--build");
    }

    private void run(Duration timeout, String... arguments) throws IOException, InterruptedException {
        List<String> command = new ArrayList<>(List.of("docker", "compose"));
        command.addAll(List.of(arguments));
        Process process = new ProcessBuilder(command).inheritIO().start();
        if (!process.waitFor(timeout.toMillis(), TimeUnit.MILLISECONDS)) {
            process.destroyForcibly();
            throw new IllegalStateException("Timeout (" + timeout + ") running: " + String.join(" ", command));
        }
        if (process.exitValue() != 0) {
            throw new IllegalStateException("Command failed with exit code " + process.exitValue() + ": " + String.join(" ", command));
        }
    }

    public void down() throws IOException, InterruptedException {
        run(COMMAND_TIMEOUT, "down", "-v");
    }

    public void kill(String service) throws IOException, InterruptedException {
        run(COMMAND_TIMEOUT, "kill", service);
    }

    public void start(String service) throws IOException, InterruptedException {
        run(COMMAND_TIMEOUT, "start", service);
    }

    public void copyDatabase(String service, Path target) throws IOException, InterruptedException {
        run(COMMAND_TIMEOUT, "cp", service + ":" + DATABASE_PATH_IN_CONTAINER, target.toString());
    }
}