package integration.testkit;

import java.io.IOException;
import java.net.ServerSocket;

public final class FreePort {

    public static int find() throws IOException {
        try (ServerSocket socket = new ServerSocket(0)) {
            return socket.getLocalPort();
        }
    }
}