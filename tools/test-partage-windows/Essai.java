import java.util.*;
import jcifs.CIFSContext;
import jcifs.config.PropertyConfiguration;
import jcifs.context.BaseContext;
import jcifs.smb.*;

/** Connexion d'essai à un partage : titre, hôte, identifiant (« - » : invité), mot de passe, partage (« - » ou « + » : la liste), puis réglages clé=valeur. */
public class Essai {
    public static void main(String[] a) throws Exception {
        Properties p = new Properties();
        // Mêmes réglages que core/…/lan/Smb.kt.
        for (String s : new String[] { "jcifs.smb.client.minVersion=SMB1", "jcifs.smb.client.maxVersion=SMB302", "jcifs.resolveOrder=DNS",
                "jcifs.smb.client.connTimeout=6000", "jcifs.smb.client.responseTimeout=20000", "jcifs.smb.client.soTimeout=60000",
                "jcifs.smb.client.dfs.disabled=true", "jcifs.smb.client.ipcSigningEnforced=false" }) set(p, s);
        for (int i = 5; i < a.length; i++) set(p, a[i]);
        BaseContext b = new BaseContext(new PropertyConfiguration(p));
        String user = a[2], domain = "";
        if (user.contains("\\")) { domain = user.substring(0, user.indexOf('\\')); user = user.substring(user.indexOf('\\') + 1); }
        CIFSContext c = user.equals("-") ? b.withGuestCrendentials() : b.withCredentials(new NtlmPasswordAuthenticator(domain, user, a[3]));
        long t = System.currentTimeMillis();
        StringBuilder r = new StringBuilder();
        try {
            // « + » : la liste comme l'affichait l'appli jusqu'à la 1.1.1 (type demandé à chaque partage) ; « - » : comme maintenant.
            boolean root = a[4].equals("-") || a[4].equals("+");
            for (SmbFile f : new SmbFile("smb://" + a[1] + "/" + (root ? "" : a[4] + "/"), c).listFiles()) {
                if (root && (a[4].equals("+") ? f.getType() : f.getLocator().getType()) != SmbFile.TYPE_SHARE) continue;
                if (root && f.getName().endsWith("$/")) continue;
                r.append(f.getName()).append(' ');
            }
            r.insert(0, "OK    ");
        } catch (Throwable e) {
            r = new StringBuilder("ECHEC ");
            for (Throwable x = e; x != null; x = x.getCause()) {
                r.append("\n        ").append(x.getClass().getSimpleName()).append(" : ").append(x.getMessage());
                if (x instanceof SmbException) r.append(String.format(" [0x%08X]", ((SmbException) x).getNtStatus()));
            }
        }
        System.out.printf("%-58s %6d ms  %s%n", a[0], System.currentTimeMillis() - t, r);
        System.exit(0);
    }
    private static void set(Properties p, String s) { int i = s.indexOf('='); p.setProperty(s.substring(0, i), s.substring(i + 1)); }
}
