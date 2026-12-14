package com.solfege.master;

import android.content.Context;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Pont entre l'onglet « Séparer » et l'onglet « Import » : chaque chanson séparée et analysée est rangée
 * dans la mémoire de l'appli (fichiers/separations/&lt;titre&gt;.json) avec le solfège chiffré de ses 4 voix,
 * sa tonalité (Do = …) et son tempo. L'onglet Import les relit avec « Import de la séparation analysée ».
 */
public final class SeparStore {
    private SeparStore() {}

    public static final class Entry {
        String title = "";
        long date;
        int tonicPc;
        int bpm = 90;
        boolean minor;
        boolean solo;
        boolean inferred; // Alto/Ténor/Basse proposés par le cours à partir du soprano.
        boolean aiHarmony; // ... et trouvés par l'IA (faux par défaut : anciennes séparations).
        final String[] voices = {"", "", "", ""};   // solfège chiffré de S, A, T, B
        final int[] counts = new int[4];
        int measures;
        double seconds;

        int total() { return counts[0] + counts[1] + counts[2] + counts[3]; }
    }

    private static File dir(Context c) {
        File d = new File(c.getFilesDir(), "separations");
        if (!d.exists()) d.mkdirs();
        return d;
    }

    static String safe(String s) {
        String t = s == null ? "" : s.replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]", "_").trim();
        if (t.length() > 80) t = t.substring(0, 80);
        // pas de point en tête (fichier caché, « .. ») ni en fin de nom
        t = t.replaceAll("^\\.+", "").replaceAll("[.\\s]+$", "").trim();
        return t.isEmpty() ? "chanson" : t;
    }

    private static JSONObject toJson(Entry e) throws Exception {
        return new JSONObject()
                .put("titre", e.title)
                .put("date", e.date)
                .put("tonique", e.tonicPc)
                .put("bpm", e.bpm)
                .put("mineur", e.minor)
                .put("solo", e.solo)
                .put("harmonie_depuis_soprano", e.inferred)
                .put("harmonie_ia", e.aiHarmony)
                .put("voix", new JSONArray(java.util.Arrays.asList(e.voices)))
                .put("notes", new JSONArray().put(e.counts[0]).put(e.counts[1]).put(e.counts[2]).put(e.counts[3]))
                .put("mesures", e.measures)
                .put("duree", e.seconds);
    }

    private static void writeAtomic(File d, String title, JSONObject o) throws Exception {
        if (!d.exists()) d.mkdirs();
        File f = new File(d, safe(title) + ".json");
        File tmp = new File(d, safe(title) + ".json.tmp");
        FileOutputStream out = new FileOutputStream(tmp);
        try {
            out.write(o.toString().getBytes("UTF-8"));
        } finally {
            out.close();
        }
        // renameTo remplace l'ancien fichier ; on ne supprime l'ancien qu'en dernier recours
        if (!tmp.renameTo(f)) {
            //noinspection ResultOfMethodCallIgnored
            f.delete();
            if (!tmp.renameTo(f)) {
                //noinspection ResultOfMethodCallIgnored
                tmp.delete();
                throw new java.io.IOException("écriture impossible");
            }
        }
    }

    static synchronized void save(Context c, Entry e) throws Exception {
        writeAtomic(dir(c), e.title, toJson(e));
    }

    /**
     * Sauve la séparation sous le nom donné dans SolfegeMaster/separations (et dans la mémoire de l'appli),
     * pour la relire plus tard sans connexion et même après une réinstallation. Un même nom remplace
     * la version précédente. Renvoie le chemin à montrer.
     */
    static synchronized String saveToFolder(Context c, Entry e, String name) throws Exception {
        if (!AppFolder.hasAccess(c) || !AppFolder.ensureDirs())
            throw new Exception("autorisez d'abord l'accès aux fichiers pour créer le dossier SolfegeMaster");
        String nm = name == null || name.trim().isEmpty() ? e.title : name.trim();
        Entry k = new Entry();
        k.title = nm;
        k.date = System.currentTimeMillis();
        k.tonicPc = e.tonicPc;
        k.bpm = e.bpm;
        k.minor = e.minor;
        k.solo = e.solo;
        k.inferred = e.inferred;
        k.aiHarmony = e.aiHarmony;
        System.arraycopy(e.voices, 0, k.voices, 0, 4);
        System.arraycopy(e.counts, 0, k.counts, 0, 4);
        k.measures = e.measures;
        k.seconds = e.seconds;
        JSONObject o = toJson(k);
        writeAtomic(AppFolder.separDir(), nm, o);
        writeAtomic(dir(c), nm, o);
        return AppFolder.ROOT + "/" + AppFolder.SEPAR_DIR + "/" + safe(nm) + ".json";
    }

    private static void readDir(File d, List<Entry> out) {
        File[] fs = d == null ? null : d.listFiles();
        if (fs == null) return;
        for (File f : fs) {
            if (!f.getName().endsWith(".json")) continue;
            try {
                FileInputStream in = new FileInputStream(f);
                ByteArrayOutputStream bo = new ByteArrayOutputStream();
                try {
                    byte[] b = new byte[16384];
                    int r;
                    while ((r = in.read(b)) > 0) bo.write(b, 0, r);
                } finally {
                    in.close();
                }
                JSONObject o = new JSONObject(new String(bo.toByteArray(), "UTF-8"));
                Entry e = new Entry();
                e.title = o.optString("titre", f.getName().replace(".json", ""));
                e.date = o.optLong("date", f.lastModified());
                e.tonicPc = Math.max(0, Math.min(11, o.optInt("tonique", 0)));
                e.bpm = o.optInt("bpm", 90);
                e.minor = o.optBoolean("mineur", false);
                e.solo = o.optBoolean("solo", false);
                e.inferred = o.optBoolean("harmonie_depuis_soprano", false);
                e.aiHarmony = o.optBoolean("harmonie_ia", false);
                JSONArray v = o.optJSONArray("voix");
                JSONArray n = o.optJSONArray("notes");
                for (int i = 0; i < 4; i++) {
                    if (v != null) e.voices[i] = v.optString(i, "");
                    if (n != null) e.counts[i] = n.optInt(i, 0);
                }
                e.measures = o.optInt("mesures", 0);
                e.seconds = o.optDouble("duree", 0);
                // même titre dans les deux dossiers : on garde la version la plus récente
                boolean dup = false;
                for (int i = 0; i < out.size(); i++) {
                    if (safe(out.get(i).title).equals(safe(e.title))) {
                        dup = true;
                        if (e.date > out.get(i).date) out.set(i, e);
                        break;
                    }
                }
                if (!dup) out.add(e);
            } catch (Exception ignored) {
                // fichier abîmé : ignoré
            }
        }
    }

    /** Les chansons séparées (mémoire de l'appli + dossier SolfegeMaster/separations), la plus récente d'abord. */
    static synchronized List<Entry> list(Context c) {
        List<Entry> out = new ArrayList<>();
        readDir(dir(c), out);
        try {
            if (AppFolder.hasAccess(c)) readDir(AppFolder.separDir(), out);
        } catch (Exception ignored) { }
        Collections.sort(out, new Comparator<Entry>() {
            @Override public int compare(Entry a, Entry b) { return Long.compare(b.date, a.date); }
        });
        return out;
    }

    /** Supprime la séparation de la mémoire de l'appli et du dossier SolfegeMaster/separations. */
    static synchronized void delete(Context c, String title) {
        //noinspection ResultOfMethodCallIgnored
        new File(dir(c), safe(title) + ".json").delete();
        try {
            if (AppFolder.hasAccess(c)) new File(AppFolder.separDir(), safe(title) + ".json").delete();
        } catch (Exception ignored) { }
    }
}
