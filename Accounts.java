package realms;

import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;
import java.security.*;
import java.sql.*;
import java.util.*;

/** Users, roles and login tokens. No email anywhere. */
final class Accounts {
    record User(long id, String name, String role, long created) {
        boolean canEdit() { return role.equals("admin") || role.equals("moderator") || role.equals("mapper"); }
        boolean isAdmin() { return role.equals("admin"); }
    }

    static final List<String> ROLES = List.of("admin", "moderator", "mapper", "viewer");
    static final User GUEST = new User(0, "guest", "mapper", 0);
    private static final SecureRandom RNG = new SecureRandom();
    private final GeoDb db;

    Accounts(GeoDb db) { this.db = db; }

    static void validateNewAccount(String name, String pass) {
        if (name == null || name.trim().length() < 3) throw new IllegalArgumentException("Username must be at least 3 characters.");
        if (name.trim().length() > 60) throw new IllegalArgumentException("Username is too long.");
        if (pass == null || pass.length() < 4) throw new IllegalArgumentException("Password must be at least 4 characters.");
    }

    private static String hash(String pass, byte[] salt) {
        try {
            SecretKeyFactory f = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256");
            return HexFormat.of().formatHex(f.generateSecret(new PBEKeySpec(pass.toCharArray(), salt, 60_000, 256)).getEncoded());
        } catch (Exception e) { throw new IllegalStateException(e); }
    }

    User create(String name, String pass, String role) throws SQLException {
        validateNewAccount(name, pass);
        if (!ROLES.contains(role)) throw new IllegalArgumentException("Unknown role " + role);
        name = name.trim();
        synchronized (db.writeLock) {
            try (Connection c = db.conn()) {
                try (PreparedStatement q = c.prepareStatement("SELECT 1 FROM users WHERE LOWER(name)=LOWER(?)")) {
                    q.setString(1, name);
                    if (q.executeQuery().next()) throw new IllegalArgumentException("That username is taken.");
                }
                long id;
                try (ResultSet rs = c.createStatement().executeQuery("SELECT COALESCE(MAX(id),0)+1 FROM users")) { rs.next(); id = rs.getLong(1); }
                byte[] salt = new byte[16];
                RNG.nextBytes(salt);
                long now = System.currentTimeMillis() / 1000;
                try (PreparedStatement p = c.prepareStatement("INSERT INTO users(id,name,salt,hash,role,created) VALUES(?,?,?,?,?,?)")) {
                    p.setLong(1, id); p.setString(2, name); p.setString(3, HexFormat.of().formatHex(salt));
                    p.setString(4, hash(pass, salt)); p.setString(5, role); p.setLong(6, now);
                    p.executeUpdate();
                }
                db.userNames.put(id, name);
                return new User(id, name, role, now);
            }
        }
    }

    User authenticate(String name, String pass) {
        if (name == null || pass == null) return null;
        try (Connection c = db.conn(); PreparedStatement q = c.prepareStatement("SELECT id,name,salt,hash,role,created FROM users WHERE LOWER(name)=LOWER(?)")) {
            q.setString(1, name.trim());
            ResultSet rs = q.executeQuery();
            if (!rs.next()) { hash(pass, new byte[16]); return null; }   // keep timing similar
            byte[] salt = HexFormat.of().parseHex(rs.getString(3));
            if (!MessageDigest.isEqual(hash(pass, salt).getBytes(), rs.getString(4).getBytes())) return null;
            return new User(rs.getLong(1), rs.getString(2), rs.getString(5), rs.getLong(6));
        } catch (SQLException e) { throw new RuntimeException(e); }
    }

    User byId(long id) {
        if (id == 0) return GUEST;
        try (Connection c = db.conn(); PreparedStatement q = c.prepareStatement("SELECT id,name,role,created FROM users WHERE id=?")) {
            q.setLong(1, id);
            ResultSet rs = q.executeQuery();
            return rs.next() ? new User(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getLong(4)) : null;
        } catch (SQLException e) { throw new RuntimeException(e); }
    }

    List<User> list() throws SQLException {
        List<User> l = new ArrayList<>();
        try (Connection c = db.conn(); ResultSet rs = c.createStatement().executeQuery("SELECT id,name,role,created FROM users ORDER BY id")) {
            while (rs.next()) l.add(new User(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getLong(4)));
        }
        return l;
    }

    void setRole(long uid, String role) throws SQLException {
        if (!ROLES.contains(role)) throw new IllegalArgumentException("Unknown role " + role);
        try (Connection c = db.conn(); PreparedStatement p = c.prepareStatement("UPDATE users SET role=? WHERE id=?")) {
            p.setString(1, role); p.setLong(2, uid); p.executeUpdate();
        }
    }

    String newToken(long uid) throws SQLException {
        byte[] b = new byte[32];
        RNG.nextBytes(b);
        String t = Base64.getUrlEncoder().withoutPadding().encodeToString(b);
        try (Connection c = db.conn(); PreparedStatement p = c.prepareStatement("INSERT INTO tokens(token,uid,created) VALUES(?,?,?)")) {
            p.setString(1, t); p.setLong(2, uid); p.setLong(3, System.currentTimeMillis() / 1000);
            p.executeUpdate();
        }
        return t;
    }

    User byToken(String token) {
        if (token == null || token.isEmpty()) return null;
        try (Connection c = db.conn(); PreparedStatement q = c.prepareStatement("SELECT uid FROM tokens WHERE token=?")) {
            q.setString(1, token);
            ResultSet rs = q.executeQuery();
            return rs.next() ? byId(rs.getLong(1)) : null;
        } catch (SQLException e) { throw new RuntimeException(e); }
    }

    void dropToken(String token) {
        try (Connection c = db.conn(); PreparedStatement p = c.prepareStatement("DELETE FROM tokens WHERE token=?")) {
            p.setString(1, token); p.executeUpdate();
        } catch (SQLException ignored) {}
    }
}
