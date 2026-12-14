package com.solfege.master;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

/**
 * Côté « cours Sofa » de la séparation : reçoit les notes du chant trouvées par la séparation
 * (hauteur, début, fin) et décide, note après note, laquelle est chantée par le Soprano, l'Alto, le Ténor
 * ou la Basse. Le résultat est écrit en solfège chiffré (d r m f s l t), exactement le format de l'onglet
 * Import, avec la tonalité (Do = …) et le tempo trouvés.
 *
 * Étapes : nettoyage des notes → tempo et grille rythmique (quart de temps) → tonalité (la tonique
 * du solfège est le Do de la gamme majeure, ou la mineure relative) → répartition S/A/T/B en gardant
 * l'ordre des voix (Soprano au-dessus de l'Alto, etc.) → écriture en mesures de 4 temps.
 * Aucune dépendance Android.
 */
public final class VoiceSplitter {
    private VoiceSplitter() {}

    /** Même « do non marqué » de chaque voix que SolfaParser (S, A, T, B). */
    private static final int[] BASE_MIDI = {60, 60, 48, 48};
    /** Hauteur habituelle de chaque voix, pour les notes sans passé. */
    private static final double[] CENTER = {70, 62, 54, 46};
    private static final int[] LOW = {57, 52, 43, 36};
    private static final int[] HIGH = {84, 77, 69, 62};
    /** Note la plus basse acceptée pour une mélodie de Soprano. */
    private static final int SOPRANO_MIN = 55;

    private static final int SPB = 4;            // quarts de temps par temps
    private static final int BEATS_PER_MEASURE = 4;
    private static final int REST = 0, ONSET = 1, HOLD = 2;

    public static final class Result {
        public final String[] texts = {"", "", "", ""};   // solfège chiffré de S, A, T, B
        public final int[] counts = new int[4];             // notes par voix
        public int tonicPc = 0;                             // Do = … (0 = Do … 11 = Si), comme l'onglet Import
        public int bpm = 90;
        public boolean minor = false;                       // la chanson est en mineur : le Do est celui de la gamme relative
        public int measures = 0;
        public boolean solo = false;                        // une seule voix chante : tout est confié à une seule partie
        public int dropped = 0;                             // notes écartées (plus de 4 voix en même temps)
        public double seconds = 0;
        public boolean aiHarmony = false;                   // Alto/Ténor/Basse trouvés (au moins en partie) par l'IA
        public int aiNotes = 0;                             // notes dont les trois voix viennent de l'IA
        public int localNotes = 0;                          // notes remplacées par le cours local
        public String aiError = "";                         // pourquoi l'IA n'a pas (tout) fait
        public int totalNotes() { return counts[0] + counts[1] + counts[2] + counts[3]; }
    }

    private static final class Q {
        int pitch, s, e, vel, voice = -1;
        Q(int p, int s, int e, int v) { pitch = p; this.s = s; this.e = e; vel = v; }
    }

    // ------------------------------------------------------------------ point d'entrée

    /**
     * @param forceSolo vrai si le chant a été analysé note par note (une seule voix) : tout va dans une seule partie
     */
    public static Result split(List<PitchTranscriber.Note> in, boolean forceSolo) {
        Result r = new Result();
        List<PitchTranscriber.Note> notes = clean(in);
        if (notes.isEmpty()) return r;
        double endSec = 0;
        for (PitchTranscriber.Note n : notes) endSec = Math.max(endSec, n.end);
        r.seconds = endSec;

        // 1. tempo et grille
        double[] tp = tempo(notes);
        r.bpm = (int) Math.round(tp[0]);
        double T = 60.0 / r.bpm, q = T / SPB, t0 = tp[1];

        // 2. tonalité
        int[] key = key(notes);
        r.tonicPc = key[0];
        r.minor = key[1] == 1;
        boolean[] allowed = allowedPitchClasses(notes, r.tonicPc);

        // 3. notes sur la grille
        List<Q> qs = new ArrayList<>();
        for (PitchTranscriber.Note n : notes) {
            int p = snap(n.pitch, allowed);
            int s = (int) Math.round((n.start - t0) / q);
            int e = (int) Math.round((n.end - t0) / q);
            if (s < 0) s = 0;
            if (e <= s) e = s + 1;
            qs.add(new Q(p, s, e, n.velocity));
        }
        Collections.sort(qs, new Comparator<Q>() {
            @Override public int compare(Q a, Q b) {
                if (a.s != b.s) return Integer.compare(a.s, b.s);
                return Integer.compare(b.pitch, a.pitch);
            }
        });

        // 4. une seule voix, ou plusieurs ?
        r.solo = forceSolo || meanPolyphony(qs) < 1.2;
        if (r.solo) assignSolo(qs); else r.dropped = assignChoir(qs);

        // 5. écriture en solfège chiffré
        List<List<Q>> byVoice = new ArrayList<>();
        for (int v = 0; v < 4; v++) byVoice.add(new ArrayList<Q>());
        for (Q x : qs) if (x.voice >= 0) byVoice.get(x.voice).add(x);
        for (int v = 0; v < 4; v++) cleanVoice(byVoice.get(v));
        int pcShift = r.tonicPc > 6 ? r.tonicPc - 12 : r.tonicPc;
        int maxMeasures = 0;
        for (int v = 0; v < 4; v++) {
            List<Q> vn = byVoice.get(v);
            r.counts[v] = vn.size();
            if (vn.isEmpty()) continue;
            int lastEnd = 0;
            for (Q x : vn) lastEnd = Math.max(lastEnd, x.e);
            int meas = (lastEnd + SPB * BEATS_PER_MEASURE - 1) / (SPB * BEATS_PER_MEASURE);
            maxMeasures = Math.max(maxMeasures, meas);
            r.texts[v] = write(vn, meas, BASE_MIDI[v] + pcShift);
        }
        r.measures = maxMeasures;
        return r;
    }

    /** Séparation = soprano seul ; le cours d'harmonie propose ensuite les trois voix inférieures. */
    public static Result fromSoprano(List<PitchTranscriber.Note> input, double audioSeconds) {
        return fromSoprano(input, audioSeconds, null);
    }

    /** Comme ci-dessus ; avec un {@code proposer}, l'IA cherche l'Alto, le Ténor et la Basse (cours local en secours). */
    public static Result fromSoprano(List<PitchTranscriber.Note> input, double audioSeconds,
                                     SopranoAiHarmonizer.Proposer proposer) {
        Result r = new Result();
        List<PitchTranscriber.Note> soprano = PitchTranscriber.sopranoLine(input);
        if (soprano.isEmpty()) return r;
        r.bpm = (int) Math.round(tempo(soprano)[0]);
        int[] detectedKey = key(soprano);
        r.tonicPc = detectedKey[0];
        r.minor = detectedKey[1] == 1;
        double quarter = 60.0 / r.bpm / SPB;
        // Origine à zéro : ne pas effacer le silence avant la première note.
        // Un « silence » n'est écrit (0) que s'il est réel : au moins une demi-temps (et 0,25 s).
        // Les trous plus courts sont des coupures de détection (consonnes, vibrato, souffle) :
        // la note précédente est alors prolongée jusqu'à la suivante, au lieu de fabriquer des 0.
        final double minRest = Math.max(0.25, 0.5 * 60.0 / r.bpm);
        List<PitchTranscriber.Note> quantized = new ArrayList<>();
        int previousEnd = 0;
        double previousRawEnd = -1;
        for (PitchTranscriber.Note note : soprano) {
            int start = Math.max(previousEnd, (int) Math.round(note.start / quarter));
            if (!quantized.isEmpty()) {
                boolean realRest = note.start - previousRawEnd >= minRest;
                if (realRest && start == previousEnd) start++;      // un vrai silence garde au moins une subdivision
                if (!realRest && start > previousEnd) {              // coupure de détection : on relie les deux notes
                    PitchTranscriber.Note p = quantized.get(quantized.size() - 1);
                    quantized.set(quantized.size() - 1,
                            new PitchTranscriber.Note(p.pitch, p.start, start * quarter, p.velocity));
                    previousEnd = start;
                }
            }
            int end = Math.max(start + 1, (int) Math.round(note.end / quarter));
            quantized.add(new PitchTranscriber.Note(note.pitch, start * quarter, end * quarter, note.velocity));
            previousEnd = end;
            previousRawEnd = note.end;
        }
        double duration = Double.isFinite(audioSeconds) ? Math.max(0, audioSeconds) : 0;
        r.seconds = Math.max(duration, previousEnd * quarter);
        int last = Math.max(previousEnd, (int) Math.ceil(r.seconds / quarter));
        r.measures = (last + SPB * BEATS_PER_MEASURE - 1) / (SPB * BEATS_PER_MEASURE);
        List<List<PitchTranscriber.Note>> voices;
        if (proposer == null) {
            voices = SopranoHarmonizer.harmonize(quantized, r.tonicPc, r.minor);
        } else {
            SopranoAiHarmonizer.Result ai = SopranoAiHarmonizer.harmonize(quantized, r.tonicPc, r.minor, r.bpm, proposer);
            voices = ai.voices;
            r.aiNotes = ai.aiNotes;
            r.localNotes = ai.localNotes;
            r.aiError = ai.error;
            r.aiHarmony = ai.aiUsed();
        }
        int shift = r.tonicPc > 6 ? r.tonicPc - 12 : r.tonicPc;
        for (int v = 0; v < 4; v++) {
            List<Q> qs = new ArrayList<>();
            for (PitchTranscriber.Note n : voices.get(v)) qs.add(new Q(n.pitch,
                    (int) Math.round(n.start / quarter), (int) Math.round(n.end / quarter), n.velocity));
            r.counts[v] = qs.size();
            r.texts[v] = write(qs, r.measures, BASE_MIDI[v] + shift);
        }
        r.solo = false; // La source est monodique, le résultat est une proposition à quatre voix.
        return r;
    }

    // ------------------------------------------------------------------ nettoyage

    private static List<PitchTranscriber.Note> clean(List<PitchTranscriber.Note> in) {
        List<PitchTranscriber.Note> out = new ArrayList<>();
        if (in == null) return out;
        for (PitchTranscriber.Note n : in) {
            if (n.pitch < 34 || n.pitch > 90) continue;
            if (n.end - n.start < 0.07) continue;
            out.add(n);
        }
        Collections.sort(out, new Comparator<PitchTranscriber.Note>() {
            @Override public int compare(PitchTranscriber.Note a, PitchTranscriber.Note b) {
                int c = Double.compare(a.start, b.start);
                return c != 0 ? c : Integer.compare(b.pitch, a.pitch);
            }
        });
        // même hauteur coupée par un très court trou de détection (≤ 50 ms) : une seule note
        // (un vrai silence entre deux syllabes est plus long : les notes répétées restent séparées)
        List<PitchTranscriber.Note> merged = new ArrayList<>();
        PitchTranscriber.Note[] lastOf = new PitchTranscriber.Note[128];
        int[] idx = new int[128];
        for (PitchTranscriber.Note n : out) {
            PitchTranscriber.Note prev = lastOf[n.pitch];
            if (prev != null && n.start - prev.end < 0.05 && n.start >= prev.start) {
                PitchTranscriber.Note m = new PitchTranscriber.Note(n.pitch, prev.start, Math.max(prev.end, n.end),
                        Math.max(prev.velocity, n.velocity));
                merged.set(idx[n.pitch], m);
                lastOf[n.pitch] = m;
            } else {
                idx[n.pitch] = merged.size();
                merged.add(n);
                lastOf[n.pitch] = n;
            }
        }
        return merged;
    }

    // ------------------------------------------------------------------ tempo

    /** @return {bpm, instant (secondes) du premier temps de la grille} */
    static double[] tempo(List<PitchTranscriber.Note> ns) {
        double first = ns.get(0).start;
        for (PitchTranscriber.Note n : ns) first = Math.min(first, n.start);
        int n = ns.size();
        if (n < 6) return new double[]{90, first};
        double[] t = new double[n], w = new double[n];
        for (int i = 0; i < n; i++) {
            PitchTranscriber.Note x = ns.get(i);
            t[i] = x.start;
            w[i] = Math.sqrt(Math.min(1.0, x.end - x.start)) * (0.4 + 0.6 * x.velocity / 127.0);
        }
        double best = -1, bestBpm = 90, bestPhase = 0;
        for (int bpm = 60; bpm <= 150; bpm++) {
            double T = 60.0 / bpm;
            double[] r1 = resultant(t, w, T), r2 = resultant(t, w, T / 2);
            double prior = Math.exp(-0.5 * Math.pow(Math.log(bpm / 95.0) / 0.45, 2));
            double s = (0.35 * r1[0] + 0.65 * r2[0]) * prior;
            if (s > best) { best = s; bestBpm = bpm; bestPhase = r1[1]; }
        }
        double T = 60.0 / bestBpm;
        double t0 = bestPhase + T * Math.floor((first - bestPhase) / T + 0.25);   // une première note un peu avant le temps reste sur ce temps
        return new double[]{bestBpm, t0};
    }

    /** Alignement des débuts de notes sur une grille de période P : {longueur résultante 0..1, phase en secondes}. */
    private static double[] resultant(double[] t, double[] w, double P) {
        double c = 0, s = 0, sw = 0;
        for (int i = 0; i < t.length; i++) {
            double a = 2 * Math.PI * t[i] / P;
            c += w[i] * Math.cos(a);
            s += w[i] * Math.sin(a);
            sw += w[i];
        }
        if (sw <= 0) return new double[]{0, 0};
        return new double[]{Math.hypot(c, s) / sw, Math.atan2(s, c) / (2 * Math.PI) * P};
    }

    // ------------------------------------------------------------------ tonalité

    private static final double[] KEY_MAJOR = {6.35, 2.23, 3.48, 2.33, 4.38, 4.09, 2.52, 5.19, 2.39, 3.66, 2.29, 2.88};
    private static final double[] KEY_MINOR = {6.33, 2.68, 3.52, 5.38, 2.60, 3.53, 2.54, 4.75, 3.98, 2.69, 3.34, 3.17};
    private static final int[] MAJOR_STEPS = {0, 2, 4, 5, 7, 9, 11};

    private static double[] histogram(List<PitchTranscriber.Note> ns) {
        double[] h = new double[12];
        for (PitchTranscriber.Note n : ns) {
            h[n.pitch % 12] += Math.max(0.05, n.end - n.start) * (0.4 + 0.6 * n.velocity / 127.0);
        }
        return h;
    }

    /** @return {tonique du Do (0..11), 1 si la chanson est en mineur} — en mineur, le Do est la tonique de la gamme relative. */
    static int[] key(List<PitchTranscriber.Note> ns) {
        double[] h = histogram(ns);
        // la dernière note tenue d'une chanson est presque toujours la tonique : petit bonus pour cette tonalité
        PitchTranscriber.Note fin = null;
        for (PitchTranscriber.Note n : ns) {
            if (fin == null || n.end > fin.end + 0.05 || (Math.abs(n.end - fin.end) <= 0.05 && n.pitch < fin.pitch)) fin = n;
        }
        double best = -2;
        int bt = 0;
        boolean bm = true;
        for (int t = 0; t < 12; t++) {
            for (int m = 0; m < 2; m++) {
                double r = correlation(h, m == 0 ? KEY_MAJOR : KEY_MINOR, t);
                if (fin != null && fin.pitch % 12 == t) r += 0.12;
                if (r > best) { best = r; bt = t; bm = m == 0; }
            }
        }
        return bm ? new int[]{bt, 0} : new int[]{(bt + 3) % 12, 1};
    }

    private static double correlation(double[] h, double[] prof, int tonic) {
        double mh = 0, mp = 0;
        for (int i = 0; i < 12; i++) { mh += h[i]; mp += prof[i]; }
        mh /= 12; mp /= 12;
        double num = 0, dh = 0, dp = 0;
        for (int i = 0; i < 12; i++) {
            double a = h[(i + tonic) % 12] - mh, b = prof[i] - mp;
            num += a * b; dh += a * a; dp += b * b;
        }
        if (dh == 0 || dp == 0) return -2;
        return num / Math.sqrt(dh * dp);
    }

    /** Notes de la gamme + les notes hors gamme vraiment fréquentes (≥ 6 % : altérations réelles, pas des erreurs). */
    private static boolean[] allowedPitchClasses(List<PitchTranscriber.Note> ns, int tonic) {
        double[] h = histogram(ns);
        double sum = 0;
        for (double x : h) sum += x;
        boolean[] ok = new boolean[12];
        for (int s : MAJOR_STEPS) ok[(tonic + s) % 12] = true;
        for (int i = 0; i < 12; i++) if (sum > 0 && h[i] / sum >= 0.06) ok[i] = true;
        return ok;
    }

    private static int snap(int p, boolean[] ok) {
        if (ok[p % 12]) return p;
        for (int d = 1; d <= 2; d++) {
            if (ok[((p - d) % 12 + 12) % 12]) return p - d;
            if (ok[(p + d) % 12]) return p + d;
        }
        return p;
    }

    // ------------------------------------------------------------------ répartition en voix

    /** Nombre moyen de notes qui sonnent ensemble, là où il y a du chant. */
    private static double meanPolyphony(List<Q> qs) {
        int max = 0;
        for (Q x : qs) max = Math.max(max, x.e);
        int[] c = new int[max + 2];
        for (Q x : qs) for (int i = x.s; i < x.e; i++) c[i]++;
        double sum = 0, cov = 0;
        for (int v : c) if (v > 0) { sum += v; cov++; }
        return cov == 0 ? 1 : sum / cov;
    }

    /** Une seule personne chante : tout va dans la voix qui correspond à sa hauteur moyenne. */
    private static void assignSolo(List<Q> qs) {
        int[] p = new int[qs.size()];
        for (int i = 0; i < p.length; i++) p[i] = qs.get(i).pitch;
        Arrays.sort(p);
        int med = p[p.length / 2];
        int v = med >= 64 ? 0 : med >= 57 ? 1 : med >= 50 ? 2 : 3;
        Q cur = null;
        for (Q x : qs) {
            if (cur != null && x.s < cur.e) {
                if (x.s - cur.s <= 1) {                // quasi simultanées : on garde la plus forte
                    if (x.vel > cur.vel) cur.voice = -1; else continue;
                } else {
                    cur.e = x.s;                       // la nouvelle note prend le relais
                }
            }
            x.voice = v;
            cur = x;
        }
    }

    /** Chœur : le Soprano (note la plus haute) est trouvé en premier, puis l'Alto, le Ténor et la Basse sont placés en dessous. Renvoie le nombre de notes écartées. */
    private static int assignChoir(List<Q> qs) {
        final int GAP = 32;   // au-delà de 8 temps de silence, une voix « oublie » sa dernière note
        Q[] cur = new Q[4];
        int[] lastPitch = {-1, -1, -1, -1};
        int[] lastEnd = {-1000, -1000, -1000, -1000};
        int dropped = 0;
        int i = 0;
        while (i < qs.size()) {
            int j = i;
            while (j < qs.size() && qs.get(j).s == qs.get(i).s) j++;
            List<Q> group = new ArrayList<>(qs.subList(i, j));   // déjà du plus aigu au plus grave
            int s = qs.get(i).s;
            i = j;

            List<Integer> free = new ArrayList<>();
            for (int v = 0; v < 4; v++) if (cur[v] == null || cur[v].e <= s + 2) free.add(v);

            // 1) le Soprano d'abord : la ligne la plus haute est la mélodie (elle suit les pauses et les silences du chant)
            // (si le Soprano se tait et que la note la plus haute est loin de sa mélodie, c'est une autre voix qui chante : on laisse le calcul de coût la placer)
            if (free.contains(0) && !group.isEmpty() && group.get(0).pitch >= SOPRANO_MIN
                    && (lastPitch[0] < 0 || Math.abs(group.get(0).pitch - lastPitch[0]) <= (s - lastEnd[0] <= 2 ? 7 : 4) || s - lastEnd[0] > GAP)) {
                Q top = group.remove(0);
                if (cur[0] != null && cur[0].e > s) cur[0].e = s;
                top.voice = 0;
                cur[0] = top;
                lastPitch[0] = top.pitch;
                lastEnd[0] = top.e;
                free.remove(Integer.valueOf(0));
            }
            // 2) puis Alto, Ténor, Basse : seulement sous le Soprano, en gardant l'ordre des voix
            if (cur[0] != null && cur[0].e > s) {
                for (int k2 = group.size() - 1; k2 >= 0; k2--) {
                    if (group.get(k2).pitch > cur[0].pitch) { group.remove(k2); dropped++; }
                }
            }
            if (group.isEmpty()) continue;
            while (group.size() > free.size()) {   // plus de notes que de voix libres : on écarte la plus courte
                int worst = 0;
                for (int k = 1; k < group.size(); k++) {
                    if (group.get(k).e - group.get(k).s < group.get(worst).e - group.get(worst).s) worst = k;
                }
                group.remove(worst);
                dropped++;
            }
            int k = group.size();
            if (k == 0) continue;

            // voix encore en train de sonner (elles gardent leur place dans l'ordre S > A > T > B)
            int[] busyPitch = {-1, -1, -1, -1};
            for (int v = 0; v < 4; v++) if (cur[v] != null && cur[v].e > s + 2) busyPitch[v] = cur[v].pitch;

            int[] bestSel = null;
            double bestCost = Double.MAX_VALUE;
            int nf = free.size();
            for (int mask = 0; mask < (1 << nf); mask++) {
                if (Integer.bitCount(mask) != k) continue;
                int[] sel = new int[k];
                int c = 0;
                for (int b = 0; b < nf; b++) if ((mask & (1 << b)) != 0) sel[c++] = free.get(b);
                double cost = 0;
                for (int a = 0; a < k; a++) {
                    cost += cost(sel[a], group.get(a).pitch, s, lastPitch, lastEnd, busyPitch, GAP);
                }
                if (cost < bestCost) { bestCost = cost; bestSel = sel; }
            }
            for (int a = 0; a < k; a++) {
                int v = bestSel[a];
                Q x = group.get(a);
                if (cur[v] != null && cur[v].e > s) cur[v].e = s;   // chevauchement léger : la note précédente s'arrête
                x.voice = v;
                cur[v] = x;
                lastPitch[v] = x.pitch;
                lastEnd[v] = x.e;
            }
        }
        return dropped;
    }

    private static double cost(int v, int p, int s, int[] lastPitch, int[] lastEnd, int[] busyPitch, int gap) {
        double ref;
        double extra = 0;
        if (lastPitch[v] >= 0) {
            ref = s - lastEnd[v] <= gap ? lastPitch[v] : 0.5 * lastPitch[v] + 0.5 * CENTER[v];
        } else {
            ref = CENTER[v];
            extra = 3;
        }
        double c = Math.abs(p - ref) + extra;
        if (p < LOW[v]) c += 2.0 * (LOW[v] - p);
        if (p > HIGH[v]) c += 2.0 * (p - HIGH[v]);
        for (int b = 0; b < 4; b++) {
            if (b == v || busyPitch[b] < 0) continue;
            if ((v < b && p < busyPitch[b] - 1) || (v > b && p > busyPitch[b] + 1)) c += 10;   // les voix se croiseraient
        }
        return c;
    }

    /** Une voix chante une note à la fois : chevauchements coupés, petits souffles comblés (legato). */
    private static void cleanVoice(List<Q> vn) {
        Collections.sort(vn, new Comparator<Q>() {
            @Override public int compare(Q a, Q b) { return Integer.compare(a.s, b.s); }
        });
        for (int i = 0; i < vn.size(); i++) {
            Q x = vn.get(i);
            if (i + 1 < vn.size()) {
                Q nx = vn.get(i + 1);
                if (nx.s - x.e <= 1) x.e = nx.s;   // chevauchement ou souffle d'un quart de temps : la note se prolonge jusqu'à la suivante
                if (x.e <= x.s) { vn.remove(i); i--; }
            }
        }
    }

    // ------------------------------------------------------------------ écriture en solfège chiffré

    private static final String LETTERS = "drmfslt";
    // 0 d, 1 d♯, 2 r, 3 m♭, 4 m, 5 f, 6 f♯, 7 s, 8 l♭, 9 l, 10 t♭, 11 t
    private static final int[] DEG = {0, 0, 1, 2, 2, 3, 3, 4, 5, 5, 6, 6};
    private static final int[] ALT = {0, 1, 0, -1, 0, 0, 1, 0, -1, 0, -1, 0};

    static String token(int midi, int base, boolean dotted) {
        int d = midi - base;
        int oct = Math.floorDiv(d, 12);
        int r = d - 12 * oct;
        StringBuilder sb = new StringBuilder();
        sb.append(LETTERS.charAt(DEG[r]));
        if (ALT[r] > 0) sb.append('♯');
        if (ALT[r] < 0) sb.append('♭');
        if (oct > 0) for (int i = 0; i < oct; i++) sb.append('\'');
        else if (oct < 0) sb.append(oct == -1 ? "₁" : oct == -2 ? "₂" : "₃");   // octave en dessous : d₁
        return sb.toString();
    }

    private static String write(List<Q> vn, int measures, int base) {
        int total = measures * SPB * BEATS_PER_MEASURE;
        int[] type = new int[total];
        int[] pitch = new int[total];
        for (Q x : vn) {
            if (x.s >= total) continue;
            type[x.s] = ONSET;
            pitch[x.s] = x.pitch;
            for (int k = x.s + 1; k < Math.min(x.e, total); k++) type[k] = HOLD;
        }
        StringBuilder out = new StringBuilder();
        for (int m = 0; m < measures; m++) {
            if (m > 0) out.append(m % 4 == 0 ? " |\n" : " | ");
            for (int b = 0; b < BEATS_PER_MEASURE; b++) {
                if (b > 0) out.append(':');
                String c = cell((m * BEATS_PER_MEASURE + b) * SPB, type, pitch, base);
                // un '-' seul au dernier temps de la mesure se lirait comme un silence : on écrit '_' pour la tenue
                if (b == BEATS_PER_MEASURE - 1 && c.equals("-")) c = "_";
                out.append(c);
            }
        }
        return out.toString();
    }

    private static String atom(int i, int[] type, int[] pitch, int base, boolean dotted) {
        if (type[i] == ONSET) return token(pitch[i], base, dotted);
        return type[i] == HOLD ? "-" : "0";
    }

    private static String cell(int i, int[] type, int[] pitch, int base) {
        boolean h1 = type[i + 1] == HOLD, h2 = type[i + 2] == HOLD, h3 = type[i + 3] == HOLD;
        if (h1 && h2 && h3) return atom(i, type, pitch, base, false);                       // un seul son (ou un tiret) sur tout le temps
        if (type[i] == REST && type[i + 1] == REST && type[i + 2] == REST && type[i + 3] == REST) return "0";
        if (h1 && h3) return atom(i, type, pitch, base, true) + "." + atom(i + 2, type, pitch, base, true);   // deux moitiés
        return atom(i, type, pitch, base, true) + "." + atom(i + 1, type, pitch, base, true) + "."
                + atom(i + 2, type, pitch, base, true) + "." + atom(i + 3, type, pitch, base, true);          // quatre quarts
    }
}
