package integration.testkit;

import java.io.IOException;
import java.net.ServerSocket;

// trova una porta libera sul computer
public final class FreePort {

    // trova una porta libera. Ci potrebbe essere una race condition tra il momento in cui il metodo è chiamato e l'utilizzo effettivo della porta: un altro processo sul pc potrebbe prenderla prima
    public static int find() throws IOException {
        try (ServerSocket socket = new ServerSocket(0)) {
            return socket.getLocalPort();
        }
    }
}