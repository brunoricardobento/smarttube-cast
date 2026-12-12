package app.castbridge;

/** A subtitle track of the video (YouTube's timed text, as WebVTT) */
public final class Caption {
    /** e.g. "pt", "en" */
    public final String language;
    /** What the list shows, e.g. "Português (gerado automaticamente)" */
    public final String name;
    public final String url;
    /** Automatic speech recognition */
    public final boolean auto;

    public Caption(String language, String name, String url, boolean auto) {
        this.language = language != null ? language : "";
        this.name = name != null && !name.isEmpty() ? name : this.language;
        this.url = url;
        this.auto = auto;
    }
}
