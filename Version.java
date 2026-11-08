package realms;

/** Single source of truth for version numbers shown in the launcher, exe and API. */
public final class Version {
    private Version() {}
    public static final String APP = "1.3.0";
    /** Engine version a planet is created with / migrated to. Planets remember theirs. */
    public static final String ENGINE = "1.3.0";
    /** Planet on-disk format. Bumped only when migration is needed. */
    public static final int FORMAT = 1;
    public static final String NAME = "OpenStreetMap Realms";
    public static final String GENERATOR = "OpenStreetMap Realms " + APP;
}
