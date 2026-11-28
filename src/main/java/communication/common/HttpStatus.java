package communication.common;

// codici di stato http
public final class HttpStatus {

    public static final int OK = 200;
    public static final int CREATED = 201;
    public static final int NO_CONTENT = 204;
    public static final int BAD_REQUEST = 400;
    public static final int CONFLICT = 409;
    public static final int EXPIRED = 410;
    private static final int SUCCESS_MIN = 200;
    private static final int SUCCESS_BOUND = 300;
    private static final int SERVER_ERROR_MIN = 500;

    // il messaggio è stato ricevuto ed elaborato (ack)
    public static boolean isSuccess(int statusCode) {
        return statusCode >= SUCCESS_MIN && statusCode < SUCCESS_BOUND;
    }

    // errore del server, il messaggio viene ritentato
    public static boolean isServerError(int statusCode) {
        return statusCode >= SERVER_ERROR_MIN;
    }
}