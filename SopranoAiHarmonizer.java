package com.solfege.master;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Après la séparation (soprano seul), l'IA cherche les trois autres voix : Alto, Ténor et Basse.
 * L'IA ne reçoit que la mélodie (hauteurs, durées, silences) et la tonalité ; elle répond avec une hauteur
 * MIDI par note et par voix. Le code vérifie ensuite chaque note (ordre des voix, tessitures, écarts) :
 * toute note refusée, toute réponse illisible ou toute panne réseau est remplacée par le cours d'harmonie
 * local {@link SopranoHarmonizer}. Les hauteurs, débuts et fins du soprano ne sont jamais modifiés.
 * Aucune dépendance Android : le réseau est fourni par l'appelant (interface {@link Proposer}).
 */
public final class SopranoAiHarmonizer {
    private SopranoAiHarmonizer() {}

    /** Envoie une consigne à l'IA et renvoie son texte brut. */
    public interface Proposer {
        String complete(String prompt) throws Exception;
    }

    private static final class BadAnswer extends Exception {
        BadAnswer(String m) { super(m); }
    }

    public static final class Result {
        public final List<List<PitchTranscriber.Note>> voices = new ArrayList<>();
        public int aiNotes;        // notes dont l'Alto/Ténor/Basse viennent de l'IA
        public int localNotes;     // notes remplacées par le cours local (refus ou panne)
        public int parallels;      // quintes/octaves parallèles restantes (information, non bloquant)
        public String error = "";  // première erreur rencontrée (réseau, réponse illisible…)
        public boolean aiUsed() { return aiNotes > 0; }
    }

    /** Alto, Ténor, Basse : mêmes tessitures que le cours local. */
    static final int[] LOW = {48, 43, 36};
    static final int[] HIGH = {77, 69, 62};
    /** Taille maximale d'un envoi à l'IA (en notes). */
    static final int CHUNK = 40;
    /** La mélodie est toujours découpée en 4 envois au minimum (davantage si elle est longue). */
    static final int MIN_PARTS = 4;
    /** Un envoi garde au moins 4 notes, sinon l'IA perd le contexte musical. */
    static final int MIN_CHUNK = 4;

    /** Nombre de notes par envoi : au moins {@link #MIN_PARTS} envois dès que la mélodie a 16 notes ou plus. */
    static int chunkSize(int n) {
        int perPart = (n + MIN_PARTS - 1) / MIN_PARTS;
        return Math.max(MIN_CHUNK, Math.min(CHUNK, perPart));
    }

    private static final String[] NAMES = {"do", "do#", "ré", "ré#", "mi", "fa", "fa#", "sol", "sol#", "la", "la#", "si"};
    private static final String[] TONICS = {"Do", "Do#", "Ré", "Mib", "Mi", "Fa", "Fa#", "Sol", "Lab", "La", "Sib", "Si"};

    public static Result harmonize(List<PitchTranscriber.Note> soprano, int relativeMajorPc, boolean minor,
                                   int bpm, Proposer proposer) {
        // Le cours local sert de filet de sécurité et fixe la liste des notes harmonisables.
        List<List<PitchTranscriber.Note>> local = SopranoHarmonizer.harmonize(soprano, relativeMajorPc, minor);
        Result res = new Result();
        for (int v = 0; v < 4; v++) res.voices.add(new ArrayList<PitchTranscriber.Note>());
        List<PitchTranscriber.Note> s = local.get(0);
        int n = s.size();
        boolean aiDead = proposer == null;
        int[] previous = null;
        final int chunk = chunkSize(n);   // envois courts : évite « texte trop long » côté IA
        for (int from = 0; from < n; from += chunk) {
            int to = Math.min(n, from + chunk);
            int[][] ai = null;
            if (!aiDead) {
                try {
                    String text = proposer.complete(prompt(s, from, to, relativeMajorPc, minor, bpm, previous));
                    ai = parse(text, to - from);
                    if (ai == null) throw new BadAnswer("réponse de l'IA illisible (nombre de notes différent ou format inattendu)");
                } catch (BadAnswer e) {
                    if (res.error.isEmpty()) res.error = e.getMessage();   // ce bloc passe en local, les suivants réessaient
                } catch (Exception e) {
                    if (res.error.isEmpty()) res.error = String.valueOf(e.getMessage());
                    aiDead = true;   // clé refusée ou réseau coupé : on n'insiste pas, le cours local termine
                }
            }
            for (int i = from; i < to; i++) {
                PitchTranscriber.Note top = s.get(i);
                int[] chord = null;
                if (ai != null) {
                    int[] c = {top.pitch, ai[0][i - from], ai[1][i - from], ai[2][i - from]};
                    if (valid(c)) chord = c;
                }
                boolean fromAi = chord != null;
                if (chord == null) {
                    chord = new int[]{top.pitch, local.get(1).get(i).pitch, local.get(2).get(i).pitch,
                            local.get(3).get(i).pitch};
                }
                if (fromAi) res.aiNotes++; else res.localNotes++;
                if (previous != null && parallel(previous, chord)) res.parallels++;
                res.voices.get(0).add(top);
                for (int v = 1; v < 4; v++) {
                    res.voices.get(v).add(new PitchTranscriber.Note(chord[v], top.start, top.end, top.velocity));
                }
                previous = chord;
            }
        }
        return res;
    }

    /** Règles dures : ordre strict S > A > T > B, tessitures, écarts raisonnables entre voix voisines. */
    static boolean valid(int[] c) {
        if (!(c[0] > c[1] && c[1] > c[2] && c[2] > c[3])) return false;
        for (int v = 1; v < 4; v++) if (c[v] < LOW[v - 1] || c[v] > HIGH[v - 1]) return false;
        return c[0] - c[1] <= 19 && c[1] - c[2] <= 12 && c[2] - c[3] <= 19;
    }

    private static boolean parallel(int[] a, int[] b) {
        for (int v = 0; v < 4; v++) for (int w = v + 1; w < 4; w++) {
            int before = Math.floorMod(a[v] - a[w], 12);
            int after = Math.floorMod(b[v] - b[w], 12);
            int mv = Integer.signum(b[v] - a[v]);
            int mw = Integer.signum(b[w] - a[w]);
            if ((after == 0 || after == 7) && before == after && mv != 0 && mv == mw) return true;
        }
        return false;
    }

    static String prompt(List<PitchTranscriber.Note> s, int from, int to, int relativeMajorPc, boolean minor,
                         int bpm, int[] previous) {
        int tonic = Math.floorMod(relativeMajorPc + (minor ? 9 : 0), 12);
        StringBuilder sb = new StringBuilder();
        sb.append("Tu es professeur d'harmonie chorale. Voici la mélodie du SOPRANO d'un chant à quatre voix mixtes ")
          .append("(S, A, T, B), en ").append(TONICS[tonic]).append(minor ? " mineur" : " majeur")
          .append(". Les hauteurs sont des numéros MIDI (60 = do central). ")
          .append("Trouve l'ALTO, le TÉNOR et la BASSE qui accompagnent ce soprano, note par note : ")
          .append("à chaque note du soprano correspond UN accord, donc UNE note par voix.\n")
          .append("Règles obligatoires : ordre strict soprano > alto > ténor > basse ; ")
          .append("alto entre ").append(LOW[0]).append(" et ").append(HIGH[0]).append(", ténor entre ")
          .append(LOW[1]).append(" et ").append(HIGH[1]).append(", basse entre ").append(LOW[2]).append(" et ")
          .append(HIGH[2]).append(" ; alto à moins d'une octave du soprano, ténor à moins d'une octave de l'alto. ")
          .append("Règles de style : accords de la tonalité, basse sur la fondamentale ou le renversement, ")
          .append("mouvements conjoints dans les voix intérieures, pas de quintes ni d'octaves parallèles, ")
          .append("cadences claires en fin de phrase (après un silence, repartir sur un accord stable).\n");
        if (previous != null) {
            sb.append("Accord précédent déjà fixé (pour la continuité) : S=").append(previous[0]).append(" A=")
              .append(previous[1]).append(" T=").append(previous[2]).append(" B=").append(previous[3]).append(".\n");
        }
        sb.append("Notes du soprano (durée et silence avant la note en temps, tempo ").append(bpm).append(") :\n");
        double previousEnd = from > 0 ? s.get(from - 1).end : 0;
        double beat = 60.0 / Math.max(30, bpm);
        for (int i = from; i < to; i++) {
            PitchTranscriber.Note x = s.get(i);
            double rest = (x.start - previousEnd) / beat;
            sb.append(i - from + 1).append(". ").append(x.pitch).append(" (").append(NAMES[x.pitch % 12])
              .append(x.pitch / 12 - 1).append(") ")
              .append(String.format(Locale.ROOT, "%.2f", (x.end - x.start) / beat)).append(" temps");
            if (rest >= 0.5) sb.append(", silence avant : ").append(String.format(Locale.ROOT, "%.1f", rest)).append(" temps");
            sb.append('\n');
            previousEnd = x.end;
        }
        sb.append("Réponds UNIQUEMENT avec un objet JSON, sans texte autour et sans balises : ")
          .append("{\"A\":[...],\"T\":[...],\"B\":[...]} ; chaque tableau contient exactement ").append(to - from)
          .append(" entiers MIDI, dans l'ordre des notes ci-dessus.");
        return sb.toString();
    }

    /** @return {alto[], ténor[], basse[]} ou null si la réponse n'a pas exactement {@code count} notes par voix */
    static int[][] parse(String text, int count) {
        if (text == null) return null;
        String t = text.replaceAll("(?s)<think>.*?</think>", "");
        String[] keys = {"A", "T", "B"};
        int[][] out = new int[3][];
        for (int k = 0; k < 3; k++) {
            Matcher m = Pattern.compile("\"" + keys[k] + "\"\\s*:\\s*\\[([^\\]]*)\\]").matcher(t);
            if (!m.find()) return null;
            String body = m.group(1).trim();
            String[] parts = body.isEmpty() ? new String[0] : body.split(",");
            if (parts.length != count) return null;
            out[k] = new int[count];
            for (int i = 0; i < count; i++) {
                try {
                    out[k][i] = (int) Math.round(Double.parseDouble(parts[i].trim()));
                } catch (NumberFormatException e) {
                    return null;
                }
            }
        }
        return out;
    }
}
