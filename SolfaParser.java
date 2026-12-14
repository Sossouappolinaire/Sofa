package com.solfege.master;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Lecture du solfège chiffré (tonic sol-fa, partition hors portée) : d r m f s l t, ' = octave haute (d'),
 * un « ₁ » écrit sous la lettre (d₁) = octave en dessous (₂ = deux octaves), ',' ou '_' aussi (s, s_), ':' sépare les temps, '|' sépare les mesures.
 * Le tiret '-' (ou – —) est une PROLONGATION (la note précédente continue, comme '_') ; un temps vide ou '0' est un silence.
 * EXCEPTION : un '-' seul sur le DERNIER temps d'une mesure est un silence (la note s'arrête avant ce temps) ;
 * pour tenir la note jusqu'au bout de la mesure on écrit '_' ou '=' sur le dernier temps.
 * Le point-virgule ';' sépare des DEMI-TEMPS dans un temps (d;r = deux demi-temps).
 * Le point '.' sépare aussi des fractions égales du temps (d.r = deux demi-temps) ; dans un temps qui contient
 * un point, une virgule suivie d'une note, d'un '-' ou d'un '0' sépare des quarts de temps (d,r.m,f).
 * Pour prolonger une note sur un temps entier (blanche, ronde), on écrit '_' ou '=' seul dans le temps.
 * Aucune dépendance Android.
 */
public final class SolfaParser {
    private SolfaParser() {}

    public static final String[] TONIC_NAMES = {"Do", "Do♯", "Ré", "Mi♭", "Mi", "Fa", "Fa♯", "Sol", "La♭", "La", "Si♭", "Si"};
    private static final int[] SEMIS = {0, 2, 4, 5, 7, 9, 11};
    /** Do non marqué de chaque voix (S, A, T, B), pour la tonalité de Do. */
    private static final int[] BASE_MIDI = {60, 60, 48, 48};

    private static final Pattern NOTE = Pattern.compile(
            "(sol|do|ré|re|mi|fa|la|si|ti|[drmfslt1-7])([#♯♭b]?)((?:['’‘ʼ`´^]|,|_|[₁₂₃¹²³])*)",
            Pattern.CASE_INSENSITIVE);

    /** Virgule qui sépare deux fractions : suivie d'une note, d'un tiret (prolongation), d'un 0 ou d'un signe de prolongation. */
    private static final String COMMA_SPLIT = ",(?=[drmfsltDRMFSLT0-7\\-–—_=])";

    private static final class Cell {
        static final int NOTES = 0, HOLD = 1, REST = 2, SUB = 3;
        int type;
        boolean dash;                                   // tiret '-' seul (et non '_' ou '=')
        final List<int[]> notes = new ArrayList<>();   // {degré 0..6, altération, octave}
        final List<Cell> sub = new ArrayList<>();       // fractions de temps (type SUB), de durées égales
    }

    private static List<List<Cell>> parseVoice(String text) {
        List<List<Cell>> measures = new ArrayList<>();
        if (text == null) return measures;
        String norm = text.replace('\n', ' ').replace('\r', ' ').replace('/', '|').replace('｜', '|');
        for (String mraw : norm.split("\\|", -1)) {
            String m = mraw.replaceAll("\\s+", "");
            List<Cell> cells = new ArrayList<>();
            if (!m.isEmpty()) {
                String[] parts = m.split(":", -1);
                int last = parts.length;
                if (parts[last - 1].isEmpty()) last--;          // « d: » final : pas de temps vide
                for (int i = 0; i < last; i++) cells.add(parseCell(parts[i]));
                // Un '-' seul au bout de la mesure n'est plus une prolongation : la note s'arrête avant
                // et ce temps est un silence (la mesure garde ses 4 temps). Pour tenir la note
                // jusqu'à la mesure suivante, on écrit '_' ou '=' sur le dernier temps.
                if (!cells.isEmpty()) {
                    Cell lastCell = cells.get(cells.size() - 1);
                    if (lastCell.type == Cell.HOLD && lastCell.dash) { lastCell.type = Cell.REST; lastCell.dash = false; }
                }
            }
            measures.add(cells);
        }
        // retirer les mesures vides à la fin
        while (!measures.isEmpty() && measures.get(measures.size() - 1).isEmpty()) measures.remove(measures.size() - 1);
        return measures;
    }

    private static Cell parseCell(String s) {
        s = s.replace('·', '.').replace('•', '.');
        if (s.indexOf(';') < 0 && s.indexOf('.') >= 0) {
            // fractions de temps ; les fractions vides aux deux bouts (point de ponctuation) sont ignorées
            List<String> parts = new ArrayList<>(java.util.Arrays.asList(s.split("\\.", -1)));
            while (!parts.isEmpty() && parts.get(0).isEmpty()) parts.remove(0);
            while (!parts.isEmpty() && parts.get(parts.size() - 1).isEmpty()) parts.remove(parts.size() - 1);
            if (parts.size() >= 2) {
                Cell c = new Cell();
                c.type = Cell.SUB;
                for (String part : parts) c.sub.add(parseHalf(part));
                return c;
            }
            s = parts.isEmpty() ? "" : parts.get(0);
        }
        // point-virgule : demi-temps (chaque morceau peut contenir lui-même des points ou des quarts)
        if (s.indexOf(';') >= 0) {
            List<String> halves = new ArrayList<>(java.util.Arrays.asList(s.split(";", -1)));
            if (halves.size() >= 2) {
                Cell c = new Cell();
                c.type = Cell.SUB;
                for (String x : halves) c.sub.add(parseCell(x.replace(";", "")));
                return c;
            }
        }
        return parseSimple(s);
    }

    /** Une moitié de temps : des quarts séparés par une virgule suivie d'une note, d'un '-' ou d'un '0'. */
    private static Cell parseHalf(String s) {
        String[] q = s.split(COMMA_SPLIT, -1);
        if (q.length < 2) return parseSimple(s);
        Cell c = new Cell();
        c.type = Cell.SUB;
        for (String x : q) c.sub.add(parseSimple(x));
        return c;
    }

    private static Cell parseSimple(String s) {
        Cell c = new Cell();
        if (s.isEmpty()) { c.type = Cell.REST; return c; }
        if (s.matches("[-–—]+")) { c.type = Cell.HOLD; c.dash = true; return c; }   // tiret = prolongation (silence s'il est au bout de la mesure)
        if (s.matches("[_=]+")) { c.type = Cell.HOLD; return c; }    // prolonge aussi la note précédente
        Matcher mt = NOTE.matcher(s);
        while (mt.find()) {
            String n = mt.group(1).toLowerCase();
            int deg;
            switch (n) {
                case "d": case "do": case "1": deg = 0; break;
                case "r": case "re": case "ré": case "2": deg = 1; break;
                case "m": case "mi": case "3": deg = 2; break;
                case "f": case "fa": case "4": deg = 3; break;
                case "s": case "sol": case "5": deg = 4; break;
                case "l": case "la": case "6": deg = 5; break;
                default: deg = 6; break;            // t, si, ti, 7
            }
            String acc = mt.group(2);
            int alter = acc.isEmpty() ? 0 : (acc.equals("#") || acc.equals("♯")) ? 1 : -1;
            int oct = 0;
            for (char ch : mt.group(3).toCharArray()) {
                if (ch == ',' || ch == '_' || ch == '₁' || ch == '¹') oct--;      // octave en dessous
                else if (ch == '₂' || ch == '²') oct -= 2;
                else if (ch == '₃' || ch == '³') oct -= 3;
                else oct++;                                                     // apostrophe : octave au-dessus
            }
            c.notes.add(new int[]{deg, alter, oct});
        }
        c.type = c.notes.isEmpty() ? Cell.REST : Cell.NOTES;
        return c;
    }

    /**
     * Contrôle des cages : dans chaque mesure, la somme des temps (notes + silences + pauses + tenues)
     * doit valoir 4 (mesure à 4 temps) ou 2 (mesure à 2 temps). Un temps vide compte (« :s:s:s » = 4 temps).
     * Une cage entièrement vide (voix qui n'entre pas encore) est acceptée.
     * @return un message par cage anormale (vide si tout est correct)
     */
    public static List<String> checkMeasures(String[] texts) {
        List<String> problems = new ArrayList<>();
        for (int v = 0; v < 4; v++) {
            List<List<Cell>> meas = parseVoice(v < texts.length ? texts[v] : "");
            for (int k = 0; k < meas.size(); k++) {
                int beats = meas.get(k).size();
                if (beats != 0 && beats != 2 && beats != 4 && problems.size() < 12)
                    problems.add("Mesure " + (k + 1) + ", " + ScoreModel.VOICE_NAMES[v] + " : " + beats
                            + " temps au lieu de 4 (ou 2)");
            }
        }
        return problems;
    }

    /** Tonalité (0..11, Do = 0) à partir d'un nom comme « Do », « Sol », « Mib », « F# »… ; -1 si inconnu. */
    public static int tonicFromName(String name) {
        if (name == null) return -1;
        String n = Normalizer.normalize(name.toLowerCase().trim(), Normalizer.Form.NFD).replaceAll("\\p{M}", "");
        n = n.replace("♯", "#").replace("♭", "b").replace("majeur", "").replace("major", "").replace(" ", "");
        String[] keys = {"do", "do#", "re", "mib", "mi", "fa", "fa#", "sol", "lab", "la", "sib", "si"};
        String[] alt = {"c", "c#", "d", "eb", "e", "f", "f#", "g", "ab", "a", "bb", "b"};
        String[] enh = {"si#", "reb", "re#", "mib", "fab", "mi#", "solb", "sol#", "lab", "la#", "sib", "dob"};
        for (int i = 0; i < 12; i++) if (n.equals(keys[i]) || n.equals(alt[i]) || n.equals(enh[i])) return i;
        return -1;
    }

    /**
     * Construit les 4 voix à partir des 4 textes (S, A, T, B).
     * Les mesures sont alignées entre les voix : une mesure dure autant que la plus longue de ses versions.
     */
    public static List<ScoreModel.Voice> build(String[] texts, int tonicPc, int[] octaveShift) {
        List<ScoreModel.Voice> voices = new ArrayList<>();
        List<List<List<Cell>>> parsed = new ArrayList<>();
        int nMeas = 0;
        for (int v = 0; v < 4; v++) {
            voices.add(new ScoreModel.Voice(ScoreModel.VOICE_NAMES[v], ScoreModel.VOICE_FEMALE[v]));
            List<List<Cell>> p = parseVoice(v < texts.length ? texts[v] : "");
            parsed.add(p);
            nMeas = Math.max(nMeas, p.size());
        }
        double[] offset = new double[nMeas + 1];
        for (int k = 0; k < nMeas; k++) {
            int len = 0;
            for (int v = 0; v < 4; v++) if (k < parsed.get(v).size()) len = Math.max(len, parsed.get(v).get(k).size());
            offset[k + 1] = offset[k] + len;
        }
        int pc = tonicPc > 6 ? tonicPc - 12 : tonicPc;
        for (int v = 0; v < 4; v++) {
            int base = BASE_MIDI[v] + pc + 12 * (octaveShift == null ? 0 : octaveShift[v]);
            ScoreModel.PNote[] last = {null};
            double[] lastEnd = {-1};
            List<List<Cell>> meas = parsed.get(v);
            for (int k = 0; k < meas.size(); k++) {
                List<Cell> cells = meas.get(k);
                for (int i = 0; i < cells.size(); i++) {
                    place(voices.get(v), cells.get(i), offset[k] + i, 1.0, base, last, lastEnd);
                }
            }
        }
        return voices;
    }

    /** Place une case (un temps entier ou une fraction de temps de largeur {@code width}) dans la voix. */
    private static void place(ScoreModel.Voice voice, Cell c, double start, double width, int base,
                              ScoreModel.PNote[] last, double[] lastEnd) {
        if (c.type == Cell.SUB) {   // fractions de temps (éventuellement imbriquées : moitiés puis quarts)
            double w = width / c.sub.size();
            for (int j = 0; j < c.sub.size(); j++) place(voice, c.sub.get(j), start + j * w, w, base, last, lastEnd);
        } else if (c.type == Cell.HOLD) {
            if (last[0] != null && Math.abs(lastEnd[0] - start) < 1e-6) { last[0].dur += width; lastEnd[0] += width; }
            else last[0] = null;
        } else if (c.type == Cell.REST) {
            last[0] = null;
        } else {
            int n = c.notes.size();
            for (int j = 0; j < n; j++) {
                int[] nt = c.notes.get(j);
                ScoreModel.PNote pn = new ScoreModel.PNote();
                pn.start = start + width * j / n;
                pn.dur = width / n;
                pn.midi = base + 12 * nt[2] + SEMIS[nt[0]] + nt[1];
                pn.syl = nt[0];
                voice.notes.add(pn);
                voice.present = true;
                last[0] = pn;
                lastEnd[0] = pn.start + pn.dur;
            }
        }
    }

    /** Exemple court (début d'« Il m'a sauvé », mesures de 4 temps) pour essayer la lecture sans image. */
    public static String[] example() {
        return new String[]{
                ":s:s:s | d':_:_:_ | s:_:_:_ | r':_:_:_",
                ":m:m:m | m:_:_:_ | m:_:_:_ | t,:_:_:_",
                "| d:m:s:d' | d':d':d':d' | s:s:s:s",
                "| d:d:d:d | d:d:d:d | s,:s,:s,:s,"};
    }
}
