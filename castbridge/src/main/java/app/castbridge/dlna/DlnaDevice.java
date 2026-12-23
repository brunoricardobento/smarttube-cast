package app.castbridge.dlna;

/** A DLNA renderer (a TV) found on the network or added by its address */
public final class DlnaDevice {
    /** UPnP unique device name ("uuid:..."): the identity, so a TV that answers twice shows once */
    public final String udn;
    public final String name;
    public final String descriptionUrl;
    public final String avTransportUrl;
    public final String renderingControlUrl;
    public final String connectionManagerUrl;
    public final String host;

    public DlnaDevice(String udn, String name, String descriptionUrl, String avTransportUrl, String renderingControlUrl,
                      String connectionManagerUrl, String host) {
        this.udn = udn;
        this.name = name;
        this.descriptionUrl = descriptionUrl;
        this.avTransportUrl = avTransportUrl;
        this.renderingControlUrl = renderingControlUrl;
        this.connectionManagerUrl = connectionManagerUrl;
        this.host = host;
    }

    /** The route id in the device list */
    public String routeId() {
        return DlnaRouteProvider.ROUTE_PREFIX + udn;
    }

    @Override
    public String toString() {
        return name + " (" + host + ")";
    }
}
