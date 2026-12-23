package app.castbridge.server;

import java.util.Map;

/** A resource that also sends extra response headers (e.g. a Samsung TV's subtitle address) */
public interface HeaderResource extends MediaResource {
    Map<String, String> extraHeaders();
}
