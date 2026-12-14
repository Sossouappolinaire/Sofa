package com.solfege.master;

import android.content.ContentValues;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.pdf.PdfDocument;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;
import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;

/**
 * Export PDF d'une chanson séparée : les 4 voix (ou seulement celles qu'on choisit), avec le titre choisi
 * et une des trois formes :
 * <ul>
 * <li>{@link #LAYOUT_TOGETHER} : solfège chiffré, les voix l'une sous l'autre, mesure par mesure ;</li>
 * <li>{@link #LAYOUT_ONE_PER_PAGE} : solfège chiffré, une voix après l'autre en gros caractères ;</li>
 * <li>{@link #LAYOUT_STAFF} : portées musicales, Soprano et Alto en clé de Sol, Ténor et Basse en clé de Fa.</li>
 * </ul>
 */
public final class SeparPdf {
    private SeparPdf() {}

    public static final int LAYOUT_TOGETHER = 0, LAYOUT_ONE_PER_PAGE = 1, LAYOUT_STAFF = 2;

    public static final class Options {
        public String title = "";
        public int layout = LAYOUT_STAFF;
        public final boolean[] voices = {true, true, true, true};   // S, A, T, B
        public boolean showInfo = true;                              // tonalité, tempo, nombre de mesures
    }

    public static final class Saved {
        public Uri uri;          // lien MediaStore (Téléchargements) ou FileProvider (dossier de l'application)
        public String where;     // texte à montrer à l'utilisateur
    }

    private static final int W = 595, H = 842, M = 40;
    private static final String[] SHORT = {"S", "A", "T", "B"};

    // ------------------------------------------------------------------ point d'entrée

    public static Saved export(Context c, SeparStore.Entry e, Options o) throws Exception {
        List<Integer> inc = new ArrayList<>();
        for (int v = 0; v < 4; v++) if (o.voices[v] && e.counts[v] > 0 && !e.voices[v].trim().isEmpty()) inc.add(v);
        if (inc.isEmpty()) throw new Exception("Aucune voix à mettre dans le PDF.");
        String title = o.title == null || o.title.trim().isEmpty() ? e.title : o.title.trim();

        Pager pg = new Pager();
        try {
            pg.next();
            drawHeader(pg, e, o, title);
            if (o.layout == LAYOUT_STAFF) drawStaff(pg, e, inc);
            else if (o.layout == LAYOUT_ONE_PER_PAGE) drawOnePerPage(pg, e, inc);
            else drawTogether(pg, e, inc);
            pg.close();
            return save(c, SeparStore.safe(title) + ".pdf", pg.pdf);
        } finally {
            try { pg.finish(); } catch (Throwable ignored) { }   // page restée ouverte si le dessin a échoué
            try { pg.pdf.close(); } catch (Throwable ignored) { }
        }
    }

    // ------------------------------------------------------------------ pages

    private static final class Pager {
        final PdfDocument pdf = new PdfDocument();
        PdfDocument.Page page;
        Canvas cv;
        int n = 0;
        float y;
        final Paint foot = new Paint(Paint.ANTI_ALIAS_FLAG);

        Pager() {
            foot.setColor(Color.GRAY);
            foot.setTextSize(8);
            foot.setTextAlign(Paint.Align.CENTER);
        }

        void next() {
            finish();
            n++;
            page = pdf.startPage(new PdfDocument.PageInfo.Builder(W, H, n).create());
            cv = page.getCanvas();
            y = M;
        }

        void finish() {
            if (page == null) return;
            cv.drawText(String.valueOf(n), W / 2f, H - 18, foot);
            pdf.finishPage(page);
            page = null;
        }

        void close() { finish(); }

        void ensure(float h) { if (page == null || y + h > H - M) next(); }
    }

    private static Paint paint(float size, boolean bold, Typeface tf) {
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setColor(Color.BLACK);
        p.setTextSize(size);
        p.setTypeface(Typeface.create(tf, bold ? Typeface.BOLD : Typeface.NORMAL));
        return p;
    }

    private static void drawHeader(Pager pg, SeparStore.Entry e, Options o, String title) {
        Paint t = paint(22, true, Typeface.SERIF);
        t.setTextAlign(Paint.Align.CENTER);
        // un titre trop long est réduit pour tenir sur la largeur
        while (t.measureText(title) > W - 2 * M && t.getTextSize() > 10) t.setTextSize(t.getTextSize() - 1);
        pg.y += t.getTextSize();
        pg.cv.drawText(title, W / 2f, pg.y, t);
        pg.y += 8;
        if (o.showInfo) {
            Paint i = paint(10, false, Typeface.SANS_SERIF);
            i.setColor(Color.DKGRAY);
            i.setTextAlign(Paint.Align.CENTER);
            pg.y += 12;
            pg.cv.drawText(SeparController.describe(e), W / 2f, pg.y, i);
            pg.y += 4;
        }
        pg.y += 14;
    }

    // ------------------------------------------------------------------ solfège chiffré

    private static String[] lines(String text) {
        return text == null ? new String[0] : text.split("\n");
    }

    private static int maxLines(SeparStore.Entry e, List<Integer> inc) {
        int n = 0;
        for (int v : inc) n = Math.max(n, lines(e.voices[v]).length);
        return n;
    }

    /** Taille de police monospace pour que la ligne la plus longue tienne dans {@code width}. */
    private static float fitSize(SeparStore.Entry e, List<Integer> inc, float width, float max) {
        String widest = "";
        for (int v : inc) for (String l : lines(e.voices[v])) if (l.length() > widest.length()) widest = l;
        Paint p = paint(max, false, Typeface.MONOSPACE);
        float s = max;
        while (s > 5 && p.measureText(widest) > width) {
            s -= 0.5f;
            p.setTextSize(s);
        }
        return s;
    }

    /** Les mesures d'une ligne de texte (séparées par « | »), sans les mesures vides de la fin. */
    private static String[] measuresOf(String line) {
        if (line == null) return new String[0];
        String[] p = line.split("\\|", -1);
        int n = p.length;
        while (n > 0 && p[n - 1].trim().isEmpty()) n--;
        String[] out = new String[n];
        for (int i = 0; i < n; i++) out[i] = p[i].replaceAll("\\s+", "");
        return out;
    }

    /**
     * Mise en page « une mesure = une case » : chaque ligne du PDF est un tableau, une colonne par mesure
     * (4 temps, séparés par « : »), une barre de mesure entre deux colonnes et à chaque bord, les voix l'une
     * sous l'autre. Les mesures sont donc alignées entre les voix, et on ne passe à la mesure suivante
     * qu'après la barre, comme sur une partition en solfège chiffré écrite à la main.
     */
    private static void drawTogether(Pager pg, SeparStore.Entry e, List<Integer> inc) {
        float labelW = 18;
        int nl = maxLines(e, inc);
        int cols = 1;
        String widest = "";
        for (int v : inc) {
            for (String l : lines(e.voices[v])) {
                String[] ms = measuresOf(l);
                cols = Math.max(cols, ms.length);
                for (String m : ms) if (m.length() > widest.length()) widest = m;
            }
        }
        float tableW = W - 2 * M;
        float colW = (tableW - labelW) / cols;
        // police réduite si la mesure la plus chargée ne tient pas dans sa colonne
        float size = 11;
        Paint txt = paint(size, false, Typeface.MONOSPACE);
        while (size > 5 && txt.measureText(widest) > colW - 8) {
            size -= 0.5f;
            txt.setTextSize(size);
        }
        txt.setTextAlign(Paint.Align.CENTER);
        Paint lab = paint(size + 1, true, Typeface.SANS_SERIF);
        Paint num = paint(8, true, Typeface.SANS_SERIF);
        num.setColor(Color.DKGRAY);
        num.setTextAlign(Paint.Align.CENTER);
        Paint bar = new Paint(Paint.ANTI_ALIAS_FLAG);
        bar.setColor(Color.BLACK);
        bar.setStrokeWidth(0.9f);
        Paint thick = new Paint(Paint.ANTI_ALIAS_FLAG);
        thick.setColor(Color.BLACK);
        thick.setStrokeWidth(2f);
        float rowH = size + 7;
        int measureNo = 1;
        for (int li = 0; li < nl; li++) {
            int here = 0;                                   // nombre de mesures de cette ligne (toutes voix)
            for (int v : inc) {
                String[] ls = lines(e.voices[v]);
                if (li < ls.length) here = Math.max(here, measuresOf(ls[li]).length);
            }
            if (here == 0) continue;
            float tableH = inc.size() * rowH + 6;
            pg.ensure(tableH + 20);
            pg.y += 14;
            float top = pg.y;
            float left = M;
            float right = M + labelW + here * colW;
            // numéro de chaque mesure, au-dessus de sa colonne
            for (int k = 0; k < here; k++) {
                pg.cv.drawText(String.valueOf(measureNo + k), left + labelW + k * colW + colW / 2f, top - 3, num);
            }
            // cadre, séparation des noms de voix, barres de mesure
            pg.cv.drawLine(left, top, right, top, bar);
            pg.cv.drawLine(left, top + tableH, right, top + tableH, bar);
            pg.cv.drawLine(left, top, left, top + tableH, bar);
            pg.cv.drawLine(left + labelW, top, left + labelW, top + tableH, bar);
            for (int k = 1; k <= here; k++) {
                float bx = left + labelW + k * colW;
                boolean fin = k == here && measureNo + here - 1 >= totalMeasures(e, inc);
                pg.cv.drawLine(bx, top, bx, top + tableH, fin ? thick : bar);
            }
            // voix, l'une sous l'autre, chaque mesure centrée dans sa colonne
            float y = top + 3;
            for (int v : inc) {
                y += rowH;
                pg.cv.drawText(SHORT[v], left + 4, y - 3, lab);
                String[] ls = lines(e.voices[v]);
                String[] ms = li < ls.length ? measuresOf(ls[li]) : new String[0];
                for (int k = 0; k < ms.length && k < here; k++) {
                    pg.cv.drawText(ms[k], left + labelW + k * colW + colW / 2f, y - 3, txt);
                }
            }
            measureNo += here;
            pg.y = top + tableH + 6;
        }
        legend(pg, e, inc);
    }

    /** Nombre total de mesures du morceau (pour repérer la dernière barre, plus épaisse). */
    private static int totalMeasures(SeparStore.Entry e, List<Integer> inc) {
        int n = 0;
        for (int v : inc) {
            int c = 0;
            for (String l : lines(e.voices[v])) c += measuresOf(l).length;
            n = Math.max(n, c);
        }
        return n;
    }

    private static void drawOnePerPage(Pager pg, SeparStore.Entry e, List<Integer> inc) {
        boolean first = true;
        for (int v : inc) {
            List<Integer> one = new ArrayList<>();
            one.add(v);
            float labelW = 34;
            float size = fitSize(e, one, W - 2 * M - labelW, 13);
            Paint txt = paint(size, false, Typeface.MONOSPACE);
            Paint head = paint(15, true, Typeface.SERIF);
            Paint num = paint(8, false, Typeface.SANS_SERIF);
            num.setColor(Color.GRAY);
            if (!first) pg.next();
            first = false;
            pg.y += 14;
            pg.cv.drawText(ScoreModel.VOICE_NAMES[v] + " — " + e.counts[v] + " notes", M, pg.y, head);
            pg.y += 18;
            String[] ls = lines(e.voices[v]);
            float rowH = size + 14;
            for (int li = 0; li < ls.length; li++) {
                pg.ensure(rowH);
                pg.y += rowH;
                pg.cv.drawText((li * 4 + 1) + "", M, pg.y - 2, num);
                pg.cv.drawText(ls[li], M + labelW, pg.y - 2, txt);
            }
        }
        legend(pg, e, inc);
    }

    private static void legend(Pager pg, SeparStore.Entry e, List<Integer> inc) {
        pg.ensure(42);
        Paint p = paint(8, false, Typeface.SANS_SERIF);
        p.setColor(Color.GRAY);
        pg.y += 16;
        StringBuilder sb = new StringBuilder();
        for (int v : inc) sb.append(sb.length() == 0 ? "" : "   ").append(SHORT[v]).append(" = ").append(ScoreModel.VOICE_NAMES[v]);
        pg.cv.drawText(sb + "   ·   d' octave au-dessus, d₁ octave en dessous, : sépare les temps", M, pg.y, p);
        pg.y += 11;
        pg.cv.drawText("- note tenue (au dernier temps d'une mesure : silence), _ tenue jusqu'au bout de la mesure, 0 silence", M, pg.y, p);
    }

    // ------------------------------------------------------------------ portées

    private static final float LS = 6.5f;            // espace entre deux lignes de la portée
    private static final float STAFF_H = 4 * LS;
    private static final float VOICE_H = 56;         // une portée + place pour les lignes supplémentaires
    private static final int MEAS_PER_SYS = 4;

    // épellation des 12 demi-tons : lettre (do = 0 … si = 6) et altération, avec dièses ou avec bémols
    private static final int[] SH_L = {0, 0, 1, 1, 2, 3, 3, 4, 4, 5, 5, 6};
    private static final int[] SH_A = {0, 1, 0, 1, 0, 0, 1, 0, 1, 0, 1, 0};
    private static final int[] FL_L = {0, 1, 1, 2, 2, 3, 4, 4, 5, 5, 6, 6};
    private static final int[] FL_A = {0, -1, 0, -1, 0, 0, -1, 0, -1, 0, -1, 0};
    /** Armure (nombre de dièses > 0, de bémols < 0) de la gamme majeure qui commence sur chaque demi-ton. */
    private static final int[] KS = {0, -5, 2, -3, 4, -1, 6, 1, -4, 3, -2, 5};
    private static final int[] SHARP_LETTERS = {3, 0, 4, 1, 5, 2, 6};   // fa do sol ré la mi si
    private static final int[] FLAT_LETTERS = {6, 2, 5, 1, 4, 0, 3};    // si mi la ré sol do fa
    // position (diatonique) des altérations de l'armure, clé de Sol puis clé de Fa
    private static final int[] SHARP_POS_G = {38, 35, 39, 36, 33, 37, 34};
    private static final int[] FLAT_POS_G = {34, 37, 33, 36, 32, 35, 31};
    private static final int[] SHARP_POS_F = {24, 21, 25, 22, 19, 23, 20};
    private static final int[] FLAT_POS_F = {20, 23, 19, 22, 18, 21, 17};
    private static final int DIA_BOTTOM_G = 30;   // mi 4 : ligne du bas en clé de Sol
    private static final int DIA_BOTTOM_F = 18;   // sol 2 : ligne du bas en clé de Fa

    private static void drawStaff(Pager pg, SeparStore.Entry e, List<Integer> inc) {
        List<ScoreModel.Voice> voices = SolfaParser.build(e.voices, e.tonicPc, null);
        int total = Math.max(1, e.measures);
        for (int v : inc) {
            for (ScoreModel.PNote n : voices.get(v).notes) total = Math.max(total, (int) (n.start / 4) + 1);
        }
        int ks = KS[e.tonicPc % 12];
        boolean flats = ks < 0;
        int[] keyAlt = new int[7];
        for (int i = 0; i < Math.abs(ks); i++) keyAlt[(flats ? FLAT_LETTERS : SHARP_LETTERS)[i]] = flats ? -1 : 1;

        float x0 = M + 24;
        float clefW = 18;
        float ksW = Math.abs(ks) * 6.5f + 4;
        float contentX = x0 + clefW + ksW + 16;
        float mw = (W - M - contentX) / MEAS_PER_SYS;
        float sysH = inc.size() * VOICE_H + 22;

        Paint line = new Paint(Paint.ANTI_ALIAS_FLAG);
        line.setColor(Color.BLACK);
        line.setStrokeWidth(0.7f);
        Paint thick = new Paint(Paint.ANTI_ALIAS_FLAG);
        thick.setColor(Color.BLACK);
        thick.setStrokeWidth(2.2f);
        Paint name = paint(8, true, Typeface.SANS_SERIF);
        Paint num = paint(7, false, Typeface.SANS_SERIF);
        num.setColor(Color.GRAY);
        Paint small = paint(9, false, Typeface.SERIF);
        Paint timeP = paint(13, true, Typeface.SERIF);
        timeP.setTextAlign(Paint.Align.CENTER);

        int systems = (total + MEAS_PER_SYS - 1) / MEAS_PER_SYS;
        for (int s = 0; s < systems; s++) {
            pg.ensure(sysH);
            float top0 = pg.y + 16;
            int m0 = s * MEAS_PER_SYS;
            int nm = Math.min(MEAS_PER_SYS, total - m0);
            float endX = contentX + nm * mw;
            pg.cv.drawText(String.valueOf(m0 + 1), x0, top0 - 6, num);
            if (s == 0) {
                pg.cv.drawText("♩ = " + e.bpm, contentX, top0 - 8, small);
            }

            for (int i = 0; i < inc.size(); i++) {
                int v = inc.get(i);
                boolean bass = v >= 2;
                float top = top0 + i * VOICE_H + 14;
                // lignes de la portée
                for (int k = 0; k < 5; k++) pg.cv.drawLine(x0, top + k * LS, endX, top + k * LS, line);
                // nom de la voix et clé
                pg.cv.drawText(SHORT[v], M, top + 2 * LS + 3, name);
                drawClef(pg.cv, x0 + 2, top, bass);
                // armure
                int[] pos = bass ? (flats ? FLAT_POS_F : SHARP_POS_F) : (flats ? FLAT_POS_G : SHARP_POS_G);
                int bottom = bass ? DIA_BOTTOM_F : DIA_BOTTOM_G;
                Paint acc = paint(11, false, Typeface.SERIF);
                for (int k = 0; k < Math.abs(ks); k++) {
                    float ay = top + STAFF_H - (pos[k] - bottom) * LS / 2f;
                    pg.cv.drawText(flats ? "♭" : "♯", x0 + clefW + k * 6.5f, ay + 4, acc);
                }
                // chiffrage de mesure, au début de la chanson seulement
                if (s == 0) {
                    pg.cv.drawText("4", x0 + clefW + ksW + 7, top + 2 * LS - 1, timeP);
                    pg.cv.drawText("4", x0 + clefW + ksW + 7, top + 4 * LS - 1, timeP);
                }
                // barres de mesure
                for (int m = 0; m <= nm; m++) {
                    float bx = m == 0 ? x0 : contentX + m * mw;
                    boolean last = m0 + m >= total;
                    pg.cv.drawLine(bx, top, bx, top + STAFF_H, line);
                    if (m == nm && last) pg.cv.drawLine(bx + 2.5f, top, bx + 2.5f, top + STAFF_H, thick);
                }
                // notes
                for (ScoreModel.PNote n : voices.get(v).notes) {
                    int m = (int) (n.start / 4);
                    if (m < m0 || m >= m0 + nm) continue;
                    float nx = contentX + (m - m0) * mw + 7 + (float) ((n.start - m * 4) / 4.0) * (mw - 14);
                    drawNote(pg.cv, n, nx, top, bass, flats, keyAlt);
                }
            }
            // trait qui relie les portées au début de la ligne
            if (inc.size() > 1) {
                float yA = top0 + 14;
                float yB = top0 + (inc.size() - 1) * VOICE_H + 14 + STAFF_H;
                pg.cv.drawLine(x0, yA, x0, yB, thick);
            }
            pg.y += sysH;
        }

        pg.ensure(26);
        Paint p = paint(8, false, Typeface.SANS_SERIF);
        p.setColor(Color.GRAY);
        pg.y += 18;
        StringBuilder sb = new StringBuilder();
        for (int v : inc) sb.append(sb.length() == 0 ? "" : "   ").append(SHORT[v]).append(" = ").append(ScoreModel.VOICE_NAMES[v]);
        pg.cv.drawText(sb + "   ·   Soprano et Alto en clé de Sol, Ténor et Basse en clé de Fa", M, pg.y, p);
    }

    private static void drawClef(Canvas cv, float x, float top, boolean bass) {
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setColor(Color.BLACK);
        String glyph = bass ? "𝄢" : "𝄞";
        p.setTextSize(4 * LS);
        boolean ok = Build.VERSION.SDK_INT >= 23 && p.hasGlyph(glyph);
        if (ok) {
            // le symbole de la clé est posé sur la ligne de Sol (clé de Sol) ou de Fa (clé de Fa)
            cv.drawText(glyph, x, bass ? top + LS : top + 3 * LS, p);
        } else {
            // sans police musicale sur le téléphone : la lettre de la clé, sur sa ligne
            p.setTypeface(Typeface.create(Typeface.SERIF, Typeface.BOLD_ITALIC));
            p.setTextSize(3.4f * LS);
            cv.drawText(bass ? "F" : "G", x + 2, bass ? top + LS + 4 : top + 3 * LS + 4, p);
        }
    }

    private static void drawNote(Canvas cv, ScoreModel.PNote n, float cx, float top, boolean bass,
                                 boolean flats, int[] keyAlt) {
        int pc = ((n.midi % 12) + 12) % 12;
        int letter = flats ? FL_L[pc] : SH_L[pc];
        int alt = flats ? FL_A[pc] : SH_A[pc];
        int octave = Math.floorDiv(n.midi, 12) - 1;
        int dia = octave * 7 + letter;
        int pos = dia - (bass ? DIA_BOTTOM_F : DIA_BOTTOM_G);          // 0 = ligne du bas, 1 = interligne, 2 = ligne suivante…
        float cy = top + STAFF_H - pos * LS / 2f;

        Paint line = new Paint(Paint.ANTI_ALIAS_FLAG);
        line.setColor(Color.BLACK);
        line.setStrokeWidth(0.7f);
        // lignes supplémentaires
        if (pos <= -2) for (int p = -2; p >= pos; p -= 2) {
            float ly = top + STAFF_H - p * LS / 2f;
            cv.drawLine(cx - 6.5f, ly, cx + 6.5f, ly, line);
        }
        if (pos >= 10) for (int p = 10; p <= pos; p += 2) {
            float ly = top + STAFF_H - p * LS / 2f;
            cv.drawLine(cx - 6.5f, ly, cx + 6.5f, ly, line);
        }
        // altération, seulement si elle n'est pas déjà dans l'armure
        if (alt != keyAlt[letter]) {
            Paint a = paint(10, false, Typeface.SERIF);
            cv.drawText(alt > 0 ? "♯" : alt < 0 ? "♭" : "♮", cx - 12, cy + 3.5f, a);
        }
        // tête de note : vide pour une blanche ou plus, pleine sinon
        boolean hollow = n.dur >= 2 - 1e-6;
        Paint head = new Paint(Paint.ANTI_ALIAS_FLAG);
        head.setColor(Color.BLACK);
        head.setStyle(hollow ? Paint.Style.STROKE : Paint.Style.FILL);
        head.setStrokeWidth(1.1f);
        cv.save();
        cv.rotate(-20, cx, cy);
        cv.drawOval(new RectF(cx - 3.8f, cy - 2.7f, cx + 3.8f, cy + 2.7f), head);
        cv.restore();
        // point : noire pointée, blanche pointée
        double d = n.dur;
        boolean dotted = Math.abs(d - 1.5) < 0.01 || Math.abs(d - 3) < 0.01 || Math.abs(d - 0.75) < 0.01;
        if (dotted) {
            Paint dp = new Paint(Paint.ANTI_ALIAS_FLAG);
            dp.setColor(Color.BLACK);
            float dy = pos % 2 == 0 ? cy - LS / 4f : cy;   // un point ne se pose pas sur une ligne
            cv.drawCircle(cx + 7, dy, 1.1f, dp);
        }
        // hampe et crochets : pas de hampe pour une ronde
        if (d < 4 - 1e-6) {
            boolean up = pos < 6;
            float sx = up ? cx + 3.5f : cx - 3.5f;
            float ey = up ? cy - 3.4f * LS : cy + 3.4f * LS;
            cv.drawLine(sx, cy, sx, ey, line);
            int flags = d <= 0.26 ? 2 : d <= 0.51 ? 1 : 0;
            for (int f = 0; f < flags; f++) {
                float fy = up ? ey + f * 3 : ey - f * 3;
                cv.drawLine(sx, fy, sx + 5, up ? fy + 6 : fy - 6, line);
            }
        }
    }

    // ------------------------------------------------------------------ enregistrement

    /** Chaque enregistrement garde le nom donné ; si ce nom existe déjà, on ajoute (2), (3)… sans rien écraser. */
    private static File uniqueFile(File dir, String name) {
        File f = new File(dir, name);
        if (!f.exists()) return f;
        String base = name.toLowerCase().endsWith(".pdf") ? name.substring(0, name.length() - 4) : name;
        for (int i = 2; i < 1000; i++) {
            f = new File(dir, base + " (" + i + ").pdf");
            if (!f.exists()) return f;
        }
        return new File(dir, base + "_" + System.currentTimeMillis() + ".pdf");
    }

    private static Saved save(Context c, String name, PdfDocument pdf) throws Exception {
        Saved s = new Saved();
        // 1) dossier de l'application : SolfegeMaster/pdf (si l'accès aux fichiers est autorisé)
        try {
            if (AppFolder.hasAccess(c) && AppFolder.ensureDirs()) {
                File f = uniqueFile(AppFolder.pdfDir(), name);
                boolean ok = false;
                FileOutputStream fos = new FileOutputStream(f);
                try {
                    pdf.writeTo(fos);
                    ok = true;
                } finally {
                    fos.close();
                    if (!ok) //noinspection ResultOfMethodCallIgnored
                        f.delete();   // pas de PDF à moitié écrit
                }
                try {
                    s.uri = androidx.core.content.FileProvider.getUriForFile(c, c.getPackageName() + ".files", f);
                } catch (Exception ignored) { }
                s.where = AppFolder.ROOT + "/" + AppFolder.PDF_DIR + "/" + f.getName();
                return s;
            }
        } catch (Exception ignored) {
            // on retombe sur Téléchargements
        }
        // 2) sinon : Téléchargements (Android 10+) ou dossier propre à l'appli
        if (Build.VERSION.SDK_INT >= 29) {
            ContentValues cv = new ContentValues();
            cv.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
            cv.put(MediaStore.MediaColumns.MIME_TYPE, "application/pdf");
            cv.put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS);
            Uri uri = c.getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv);
            if (uri == null) throw new Exception("Impossible de créer le fichier dans Téléchargements.");
            OutputStream os = c.getContentResolver().openOutputStream(uri);
            if (os == null) throw new Exception("Impossible d'écrire le PDF.");
            try {
                pdf.writeTo(os);
            } finally {
                os.close();
            }
            s.uri = uri;
            s.where = "Téléchargements/" + name;
        } else {
            File dir = c.getExternalFilesDir(Environment.DIRECTORY_DOCUMENTS);
            if (dir == null) dir = c.getFilesDir();
            if (!dir.exists()) dir.mkdirs();
            File f = uniqueFile(dir, name);   // ne jamais écraser un PDF précédent
            FileOutputStream os = new FileOutputStream(f);
            try {
                pdf.writeTo(os);
            } finally {
                os.close();
            }
            s.where = f.getAbsolutePath();
            try {
                s.uri = androidx.core.content.FileProvider.getUriForFile(c, c.getPackageName() + ".files", f);
            } catch (Exception ignored) { }
        }
        return s;
    }
}
