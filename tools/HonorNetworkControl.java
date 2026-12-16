import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.os.IBinder;
import android.os.Parcel;
import android.os.Process;

/**
 * HAware / pgNetFilter UID network control helper for HONOR MagicOS 8 (Android 14 SDK34).
 *
 * Adapted from smr518/honor-v8-gms (Apache-2.0), generalized for dynamic GMS/Play UIDs
 * and verified against ROD-W09 services-magic.jar:
 *   - netpolicy (1003): isRestrictedByHaware(int uid, int pid)
 *   - netpolicy (1004): getActiveNetworkForUid(int uid)
 *   - netpolicy (1002): setHawareRule(int cmd, int[] uids, int[] values) [requires uid=1000]
 *       cmd=1: update mUidBlackList (1=allow/remove, 2=deny/add)
 *       cmd=7: update mUidWhiteList (1=allow/add, 2=remove)
 *   - network_management (1111): pgNetFilterSetRule(1, int[]{uid}, int[]{1=allow|2=deny}) [requires uid=0]
 */
public class HonorNetworkControl {
    private static IBinder service(String name) throws Exception {
        IBinder b = (IBinder) Class.forName("android.os.ServiceManager")
                .getMethod("getService", String.class)
                .invoke(null, name);
        if (b == null) {
            throw new IllegalStateException("Service not found: " + name);
        }
        return b;
    }

    private static boolean inspect(int uid) throws Exception {
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInt(uid);
            data.writeInt(0);
            if (!service("netpolicy").transact(1003, data, reply, 0)) {
                throw new IllegalStateException("Unsupported netpolicy transaction 1003");
            }
            reply.readException();
            return reply.readBoolean();
        } finally {
            data.recycle();
            reply.recycle();
        }
    }

    private static int probe(int uid) throws Exception {
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInt(uid);
            if (!service("netpolicy").transact(1004, data, reply, 0)) {
                throw new IllegalStateException("Unsupported netpolicy transaction 1004");
            }
            reply.readException();
            return reply.readInt();
        } finally {
            data.recycle();
            reply.recycle();
        }
    }

    private static boolean change(String name, int code, int cmd, int uid, int value) throws Exception {
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            if ("network_management".equals(name)) {
                data.writeInterfaceToken("android.os.INetworkManagementService");
            }
            data.writeInt(cmd);
            data.writeIntArray(new int[]{uid});
            data.writeIntArray(new int[]{value});
            if (!service(name).transact(code, data, reply, 0)) {
                throw new IllegalStateException("Unsupported transact on " + name + " code=" + code);
            }
            reply.readException();
            return reply.readInt() != 0;
        } finally {
            data.recycle();
            reply.recycle();
        }
    }

    private static final String GSERVICES_DB_PATH =
            "/data/user/0/com.google.android.gsf/databases/gservices.db";

    private static String queryMainValue(SQLiteDatabase db, String key, String fallback) {
        try (Cursor c = db.rawQuery(
                "SELECT value FROM main WHERE name=? LIMIT 1", new String[]{key})) {
            if (c.moveToFirst()) {
                String v = c.getString(0);
                if (v != null && !v.isEmpty()) {
                    return v;
                }
            }
        } catch (Exception ignored) {
        }
        return fallback;
    }

    private static String checkAndroidId() {
        try (SQLiteDatabase db = SQLiteDatabase.openDatabase(
                GSERVICES_DB_PATH, null, SQLiteDatabase.OPEN_READONLY)) {
            String v = queryMainValue(db, "android_id", "0");
            if (!"0".equals(v)) {
                return v;
            }
        } catch (Exception ignored) {
        }
        return "0";
    }

    private static void printGsfState() {
        String androidId = "0";
        String uncertified = "unknown";
        String expiry = "0";
        try (SQLiteDatabase db = SQLiteDatabase.openDatabase(
                GSERVICES_DB_PATH, null, SQLiteDatabase.OPEN_READONLY)) {
            androidId = queryMainValue(db, "android_id", "0");
            uncertified = queryMainValue(db, "uncertified_status", "0");
            expiry = queryMainValue(db, "uncertified_status_expiration_time_ms", "0");
        } catch (Exception ignored) {
        }
        System.out.println("android_id=" + androidId);
        System.out.println("uncertified_status=" + uncertified);
        System.out.println("uncertified_status_expiration_time_ms=" + expiry);
    }

    private static int parseUidArg(String s) {
        int uid = Integer.parseInt(s);
        if (uid < 10000) {
            throw new IllegalArgumentException("Expected app uid >= 10000, got " + uid);
        }
        return uid;
    }

    public static void main(String[] args) throws Exception {
        if (args.length == 1 && "check-android-id".equals(args[0])) {
            System.out.println("android_id=" + checkAndroidId());
            return;
        }
        if (args.length == 1 && "check-gsf-state".equals(args[0])) {
            printGsfState();
            return;
        }
        if (args.length < 2) {
            throw new IllegalArgumentException(
                    "Usage: inspect|probe|allow-policy|allow-packets|deny-policy|deny-packets <uid> | inspect-uids|unblock-policy|unblock-packets <uid...> | check-android-id | check-gsf-state");
        }
        String action = args[0];
        int myUid = Process.myUid();
        boolean readOnlyAction = "inspect".equals(action) || "inspect-uids".equals(action);
        if (myUid != 0 && myUid != 1000 && !(readOnlyAction && myUid == 2000)) {
            throw new SecurityException("Must run as uid 0 or 1000 (or 2000 for inspect), got " + myUid);
        }

        if ("inspect-uids".equals(action)) {
            for (int i = 1; i < args.length; i++) {
                int uid = parseUidArg(args[i]);
                System.out.println("uid=" + uid + " restricted=" + inspect(uid));
            }
            return;
        }

        if ("unblock-policy".equals(action)) {
            if (myUid != 1000) {
                throw new SecurityException("unblock-policy requires uid=1000");
            }
            boolean allClear = true;
            for (int i = 1; i < args.length; i++) {
                int uid = parseUidArg(args[i]);
                boolean before = inspect(uid);
                boolean accepted = change("netpolicy", 1002, 1, uid, 1);
                boolean wlAccepted = change("netpolicy", 1002, 7, uid, 1);
                boolean after = inspect(uid);
                if (after) allClear = false;
                System.out.println("uid=" + uid + " policy before=" + before
                        + " accepted=" + (accepted && wlAccepted) + " after=" + after);
            }
            if (!allClear) {
                System.exit(2);
            }
            return;
        }

        if ("unblock-packets".equals(action)) {
            if (myUid != 0) {
                throw new SecurityException("unblock-packets requires uid=0");
            }
            for (int i = 1; i < args.length; i++) {
                int uid = parseUidArg(args[i]);
                boolean before = inspect(uid);
                boolean accepted = change("network_management", 1111, 1, uid, 1);
                boolean after = inspect(uid);
                System.out.println("uid=" + uid + " packets before=" + before
                        + " accepted=" + accepted + " after=" + after);
            }
            System.out.println("android_id=" + checkAndroidId());
            return;
        }

        if (args.length != 2) {
            throw new IllegalArgumentException("Expected single <uid> for action: " + action);
        }
        int uid = parseUidArg(args[1]);
        System.out.println("callerUid=" + myUid + " targetUid=" + uid);

        if ("probe".equals(action)) {
            System.out.println("ActiveNetworkForUid(" + uid + ")=" + probe(uid));
            return;
        }
        System.out.println("Before restricted=" + inspect(uid));
        if ("inspect".equals(action)) {
            return;
        }

        boolean policy = action.endsWith("-policy");
        boolean packets = action.endsWith("-packets");
        boolean allow = action.startsWith("allow-");
        boolean deny = action.startsWith("deny-");
        if ((!policy && !packets) || (!allow && !deny)) {
            throw new IllegalArgumentException("Unknown action: " + action);
        }
        if (policy && myUid != 1000) {
            throw new SecurityException("*-policy requires uid=1000");
        }
        if (packets && myUid != 0) {
            throw new SecurityException("*-packets requires uid=0");
        }

        int value = allow ? 1 : 2;
        boolean accepted = change(policy ? "netpolicy" : "network_management", policy ? 1002 : 1111, 1, uid, value);
        System.out.println("accepted=" + accepted);
        System.out.println("After restricted=" + inspect(uid));
    }
}
