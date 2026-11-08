package realms;

import java.util.*;

/** One OSM element (node, way or relation) as stored by the engine. */
final class Elem {
    char type;                 // 'n' | 'w' | 'r'
    long id;
    int version = 1;
    long changeset;
    long ts;                   // epoch seconds
    long uid;
    boolean visible = true;
    int lat, lon;              // degrees * 1e7 (nodes)
    boolean hasLoc;
    long[] nodes = new long[0];                 // ways
    List<Member> members = new ArrayList<>();  // relations
    Map<String, String> tags = new LinkedHashMap<>();

    record Member(char type, long ref, String role) {}

    static String typeName(char t) { return t == 'n' ? "node" : t == 'w' ? "way" : "relation"; }

    static char typeChar(String s) {
        switch (s) {
            case "node": return 'n';
            case "way": return 'w';
            case "relation": return 'r';
            default: throw new ApiError(400, "Unknown element type " + s);
        }
    }

    String typeName() { return typeName(type); }
}

/** An error that maps straight onto an HTTP status, using the same codes as the OSM API. */
final class ApiError extends RuntimeException {
    final int status;

    ApiError(int status, String message) { super(message); this.status = status; }
}
