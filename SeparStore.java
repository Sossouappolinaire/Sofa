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
        return t.isEmpty() ? "chanson" : t;
    }

    static synchronized void save(Context c, Entry e) throws Exception {
        JSONObject o = new JSONObject()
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
        File f = new File(dir(c), safe(e.title) + ".json");
        File tmp = new File(dir(c), safe(e.title) + ".json.tmp");
        FileOutputStream out = new FileOutputStream(tmp);
        try {
            out.write(o.toString().getBytes("UTF-8"));
        } finally {
            out.close();
        }
        if (f.exists() && !f.delete()) throw new java.io.IOException("écriture impossible");
        if (!tmp.renameTo(f)) throw new java.io.IOException("écriture impossible");
    }

    /** Les chansons séparées, la plus récente d'abord. */
    static synchronized List<Entry> list(Context c) {
        List<Entry> out = new ArrayList<>();
        File[] fs = dir(c).listFiles();
        if (fs == null) return out;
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
                out.add(e);
            } catch (Exception ignored) {
                // fichier abîmé : ignoré
            }
        }
        Collections.sort(out, new Comparator<Entry>() {
            @Override public int compare(Entry a, Entry b) { return Long.compare(b.date, a.date); }
        });
        return out;
    }

    static synchronized void delete(Context c, String title) {
        //noinspection ResultOfMethodCallIgnored
        new File(dir(c), safe(title) + ".json").delete();
    }
}
