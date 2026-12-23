package app.castbridge.server;

/** Told of every request the server gets (used for the DLNA diagnostic). Called on the server's threads. */
public interface HttpLog {
    /** A request, as it arrives; its result is filled in as it is answered */
    Line request(String text);

    interface Line {
        /** Replaces the result shown next to the request */
        void result(String text);
    }
}
