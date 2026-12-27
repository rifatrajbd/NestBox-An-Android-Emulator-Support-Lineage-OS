package app.nestbox.home;

import android.content.ClipData;
import android.content.ClipDescription;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.ContextWrapper;
import android.os.Binder;
import android.os.FileObserver;
import android.os.Looper;
import android.os.Parcel;
import android.os.PersistableBundle;
import android.os.Process;
import android.os.RemoteException;
import android.system.Os;
import android.util.Log;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/**
 * Copies text between the phone's clipboard and the machine's. Not part of the app: NestBox starts
 * it as the shell user (init's nestbox-clipboard service), because Android lets no app read the clipboard in the
 * background. The other side is engine/modern/ClipboardSync.kt. They talk through two files in a
 * folder only this user can open, each moved into place whole:
 *   phone    what the phone copied
 *   machine  what the machine copied
 *   hello    is answered with the file "ready"
 *   stop     ends the program: init's own stop does not reach a machine's processes
 * The first line is "secret" for text marked as sensitive, such as a password, otherwise empty.
 */
final class Clipboard {
    private static final int MAX = 200_000; // characters; a binder call takes 1 MB
    private static final String SENSITIVE = "android.content.extra.IS_SENSITIVE";

    private static ClipboardManager clipboard;
    private static File dir;
    private static String last;
    private static FileObserver observer; // stops when it is collected

    public static void main(String[] args) throws Exception {
        if (android.os.Build.VERSION.SDK_INT == 29) serveSystem();
        dir = new File(args[0]);
        dir.mkdirs();
        Os.chmod(dir.getPath(), 0700);
        Looper.prepareMainLooper();
        Class<?> at = Class.forName("android.app.ActivityThread");
        Object thread = at.getMethod("systemMain").invoke(null);
        Context system = (Context) at.getMethod("getSystemContext").invoke(thread);
        android.os.Handler main = new android.os.Handler(Looper.getMainLooper());
        clipboard = ClipboardManager.class.getConstructor(Context.class, android.os.Handler.class).newInstance(new Shell(system), main);
        clipboard.addPrimaryClipChangedListener(Clipboard::fromMachine);
        observer = new FileObserver(dir.getPath(), FileObserver.MOVED_TO) {
            @Override public void onEvent(int event, String name) {
                if ("phone".equals(name)) main.post(Clipboard::fromPhone);
                if ("hello".equals(name)) main.post(Clipboard::ready);
                if ("stop".equals(name)) System.exit(0);
            }
        };
        observer.startWatching();
        fromPhone(); // it may have come first
        ready();
        Looper.loop();
    }

    private static void ready() {
        try {
            Files.write(new File(dir, "ready").toPath(), new byte[0]);
        } catch (Exception e) {
            Log.w("NestBoxClipboard", "ready", e);
        }
    }

    /**
     * Android 10's system image keeps its clipboard text in a service of Waydroid's desktop side, which
     * no machine has: every paste was empty. This is that service, for the system only. The system
     * looks it up once, so the program has to stay while the machine runs.
     */
    private static void serveSystem() throws Exception {
        final String name = "lineageos.waydroid.IClipboard";
        Binder service = new Binder() {
            private String text = "";

            @Override protected synchronized boolean onTransact(int code, Parcel data, Parcel reply, int flags) throws RemoteException {
                if (code != 1 && code != 2) return super.onTransact(code, data, reply, flags);
                if (getCallingUid() != Process.SYSTEM_UID) throw new SecurityException("only for the system");
                data.enforceInterface(name);
                if (code == 1) {
                    String now = data.readString();
                    text = now == null ? "" : now;
                    reply.writeNoException();
                } else {
                    reply.writeNoException();
                    reply.writeString(text);
                }
                return true;
            }
        };
        Class.forName("android.os.ServiceManager").getMethod("addService", String.class, android.os.IBinder.class)
                .invoke(null, "waydroidclipboard", service);
    }

    /** Contexts made from the system's keep its name, "android", which the clipboard refuses from this user. */
    private static final class Shell extends ContextWrapper {
        Shell(Context system) { super(system); }
        @Override public String getPackageName() { return "com.android.shell"; }
        @Override public String getOpPackageName() { return "com.android.shell"; }
    }

    private static void fromPhone() {
        File f = new File(dir, "phone");
        try {
            if (!f.isFile()) return;
            String[] s = new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8).split("\n", 2);
            f.delete();
            if (s.length < 2 || s[1].equals(last)) return;
            last = s[1];
            ClipData clip = ClipData.newPlainText(null, s[1]);
            PersistableBundle extras = new PersistableBundle();
            // It was copied on the phone, so the machine shows no "copied" preview
            extras.putBoolean("com.android.systemui.SUPPRESS_CLIPBOARD_OVERLAY", true);
            if (s[0].equals("secret")) extras.putBoolean(SENSITIVE, true);
            clip.getDescription().setExtras(extras);
            clipboard.setPrimaryClip(clip);
        } catch (Exception e) {
            Log.w("NestBoxClipboard", "from the phone", e);
        }
    }

    private static void fromMachine() {
        try {
            ClipData clip = clipboard.getPrimaryClip();
            if (clip == null || clip.getItemCount() == 0) return;
            CharSequence text = clip.getItemAt(0).getText();
            if (text == null || text.length() == 0 || text.length() > MAX || text.toString().equals(last)) return;
            last = text.toString();
            ClipDescription d = clip.getDescription();
            boolean secret = d.getExtras() != null && d.getExtras().getBoolean(SENSITIVE);
            File tmp = new File(dir, "machine.tmp");
            Files.write(tmp.toPath(), ((secret ? "secret" : "") + "\n" + last).getBytes(StandardCharsets.UTF_8));
            tmp.renameTo(new File(dir, "machine"));
        } catch (Exception e) {
            Log.w("NestBoxClipboard", "from the machine", e);
        }
    }
}
