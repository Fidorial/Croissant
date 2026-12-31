package moe.euphyllia.croissant;

import java.net.URI;

/// What tells this fork apart from Fidorial: the first lines to change.
public final class Croissant {

    /// The name of the server in the server list, on the F3 screen and in spark reports.
    public static final String NAME = "Croissant";

    /// The GitHub repository whose releases the server compares itself with.
    public static final String REPOSITORY = "Fidorial/Croissant";

    /// Where administrators are sent to download a newer build.
    public static final URI DOWNLOAD_PAGE = URI.create("https://github.com/" + REPOSITORY + "/releases");

    private Croissant() {
    }
}
