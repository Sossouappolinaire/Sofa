package com.solfege.master;

import java.util.ArrayList;
import java.util.List;

/** Cours d'harmonie local : propose A/T/B à partir du soprano, sans prétendre retrouver l'arrangement original. */
public final class SopranoHarmonizer {
    private SopranoHarmonizer() {}
    private static final int[] MAJOR = {0, 2, 4, 5, 7, 9, 11};
    private static final int[] MINOR = {0, 2, 3, 5, 7, 8, 11};
    private static final int[] LOW = {48, 43, 36};
    private static final int[] HIGH = {77, 69, 62};
    private static final int[] CENTER = {62, 54, 46};

    /** Chaque note proposée reprend exactement le début et la fin du soprano : ses silences restent des silences. */
    public static List<List<PitchTranscriber.Note>> harmonize(
            List<PitchTranscriber.Note> soprano, int relativeMajorPc, boolean minor) {
        List<List<PitchTranscriber.Note>> voices = new ArrayList<>();
        for (int v = 0; v < 4; v++) voices.add(new ArrayList<PitchTranscriber.Note>());
        if (soprano == null) return voices;
        int tonic = Math.floorMod(relativeMajorPc + (minor ? 9 : 0), 12);
        int[] scale = minor ? MINOR : MAJOR;
        int[] previous = null;
        double previousEnd = -1;
        for (PitchTranscriber.Note note : soprano) {
            if (note == null || !Double.isFinite(note.start) || !Double.isFinite(note.end)
                    || note.end <= note.start || note.pitch < 55 || note.pitch > 90) continue;
            if (note.start - previousEnd > 2.0) previous = null;
            int[] best = null;
            double bestCost = Double.POSITIVE_INFINITY;
            for (int degree = 0; degree < 7; degree++) {
                int root = (tonic + scale[degree]) % 12;
                int third = (tonic + scale[(degree + 2) % 7]) % 12;
                int fifth = (tonic + scale[(degree + 4) % 7]) % 12;
                int sopPc = note.pitch % 12;
                double nonChord = contains(sopPc, root, third, fifth) ? 0 : 35;
                for (int a = LOW[0]; a <= Math.min(HIGH[0], note.pitch - 1); a++) {
                    if (note.pitch - a > 19 || !contains(a % 12, root, third, fifth)) continue;
                    for (int t = LOW[1]; t < a && t <= HIGH[1]; t++) {
                        if (a - t > 12 || !contains(t % 12, root, third, fifth)) continue;
                        for (int b = LOW[2]; b < t && b <= HIGH[2]; b++) {
                            if (t - b > 19 || !contains(b % 12, root, third, fifth)) continue;
                            int[] candidate = {note.pitch, a, t, b};
                            double cost = nonChord + (b % 12 == root ? 0 : 3)
                                    + 2 * Math.max(0, note.pitch - a - 12);
                            for (int pc : new int[]{root, third, fifth}) {
                                if (sopPc != pc && a % 12 != pc && t % 12 != pc && b % 12 != pc) cost += 18;
                            }
                            for (int v = 1; v < 4; v++) {
                                cost += 0.15 * Math.abs(candidate[v] - CENTER[v - 1]);
                                if (previous != null) {
                                    int leap = Math.abs(candidate[v] - previous[v]);
                                    cost += leap + Math.max(0, leap - 5) * 2;
                                }
                            }
                            if (previous != null) {
                                for (int v = 0; v < 4; v++) for (int w = v + 1; w < 4; w++) {
                                    int before = Math.floorMod(previous[v] - previous[w], 12);
                                    int after = Math.floorMod(candidate[v] - candidate[w], 12);
                                    int mv = Integer.signum(candidate[v] - previous[v]);
                                    int mw = Integer.signum(candidate[w] - previous[w]);
                                    if ((after == 0 || after == 7) && before == after && mv != 0 && mv == mw) cost += 24;
                                }
                            }
                            if (cost < bestCost) { bestCost = cost; best = candidate; }
                        }
                    }
                }
            }
            if (best == null) throw new IllegalArgumentException("Soprano hors de la tessiture harmonisable : " + note.pitch);
            voices.get(0).add(note);
            for (int v = 1; v < 4; v++) voices.get(v).add(new PitchTranscriber.Note(
                    best[v], note.start, note.end, note.velocity));
            previous = best;
            previousEnd = note.end;
        }
        return voices;
    }

    private static boolean contains(int pc, int root, int third, int fifth) {
        return pc == root || pc == third || pc == fifth;
    }
}
