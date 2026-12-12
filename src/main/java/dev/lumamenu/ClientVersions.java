package dev.lumamenu;

import java.util.Map;

/**
 * Supported game versions by protocol: 771 (1.21.6) to 777 (26.3). Servers and clients may differ (ViaVersion); what
 * the Dialog screen and the shaders do depends on the client, what entities exist on both ends.
 */
final class ClientVersions {
    static final int OLDEST = 771, NEWEST = 777;
    /** Protocol covered by the depth marker and the base pack’s blur pass (26.3). */
    static final int SCOPED_BLUR = 777;
    /** First protocol whose Dialog plain-message widget pads its text by 4 on every side (1.21.11). */
    static final int PADDED_BODY = 774;
    /** First protocol with the Mannequin entity (1.21.9), which carries the cinematic camera and stand-in. */
    static final int MANNEQUIN = 773;
    private static final Map<String, Integer> SERVERS = Map.ofEntries(Map.entry("1.21.6", 771),
        Map.entry("1.21.7", 772), Map.entry("1.21.8", 772), Map.entry("1.21.9", 773), Map.entry("1.21.10", 773),
        Map.entry("1.21.11", 774), Map.entry("26.1", 775), Map.entry("26.1.1", 775), Map.entry("26.1.2", 775),
        Map.entry("26.2", 776), Map.entry("26.3", 777));

    private ClientVersions() {}

    static boolean supported(int protocol) { return protocol >= OLDEST && protocol <= NEWEST; }
    /** Protocol of a server's game version ({@code Bukkit.getMinecraftVersion()}); 0 when unsupported. */
    static int server(String version) { return SERVERS.getOrDefault(version, 0); }
    /** Dialog body padding the client draws around the plain-message text: 0 before 1.21.11, else 4. */
    static int pad(int protocol) { return protocol >= PADDED_BODY ? Calibration.PAD : 0; }
    /** Whether cinematic pages can fly a Mannequin camera between a server and a client of these protocols. */
    static boolean cinematic(int server, int client) { return Math.min(server, client) >= MANNEQUIN; }
}
