package com.solfege.master;

import android.Manifest;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.OpenableColumns;
import android.view.Gravity;
import android.view.View;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.TextView;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Isole le chant chez MVSEP et transcrit seulement le soprano (notes et silences).
 * Le cours d'harmonie local propose ensuite Alto/Ténor/Basse ; Import et le PDF reçoivent ces quatre parties.
 */
public final class SeparController {
    /** Appelé quand l'utilisateur veut ouvrir une séparation dans l'onglet Import. */
    public interface OnOpen { void open(SeparStore.Entry entry); }

    private static final String PREFS = "solfege_prefs";
    private static final int REQ_NOTIF = 102;

    private final AppCompatActivity act;
    private final ExecutorService exec = Executors.newSingleThreadExecutor();
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final SharedPreferences prefs;
    private final ActivityResultLauncher<String> picker;

    private final TextView tvSong, btnMode, btnStart, tvStatus, tvResult, btnOpen, btnPdf, btnSave;
    private final View layoutProgress;
    private final ProgressBar progress;
    private final LinearLayout list;

    private Uri songUri;
    private String songName = "";
    private volatile boolean busy = false;
    private SeparStore.Entry last;
    private OnOpen onOpen;

    public SeparController(AppCompatActivity act) {
        this.act = act;
        prefs = act.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        picker = act.registerForActivityResult(new ActivityResultContracts.GetContent(), this::onPicked);
        tvSong = act.findViewById(R.id.tvSeparSong);
        btnMode = act.findViewById(R.id.btnSeparMode);
        btnStart = act.findViewById(R.id.btnSeparStart);
        tvStatus = act.findViewById(R.id.tvSeparStatus);
        tvResult = act.findViewById(R.id.tvSeparResult);
        btnOpen = act.findViewById(R.id.btnSeparOpenImport);
        btnPdf = act.findViewById(R.id.btnSeparPdf);
        btnSave = act.findViewById(R.id.btnSeparSave);
        layoutProgress = act.findViewById(R.id.layoutSeparProgress);
        progress = act.findViewById(R.id.progressSepar);
        list = act.findViewById(R.id.separList);

        act.findViewById(R.id.btnSeparPick).setOnClickListener(v -> {
            if (busy) { toast("Une séparation est déjà en cours."); return; }
            picker.launch("audio/*");
        });
        btnMode.setOnClickListener(v -> {
            prefs.edit().putBoolean("separ_choir", !choir()).apply();
            refreshMode();
        });
        act.findViewById(R.id.btnSeparKey).setOnClickListener(v -> keyDialog());
        btnStart.setOnClickListener(v -> start());
        btnOpen.setOnClickListener(v -> { if (last != null && onOpen != null) onOpen.open(last); });
        btnPdf.setOnClickListener(v -> { if (last != null) pdfDialog(last); });
        btnSave.setOnClickListener(v -> { if (last != null) saveDialog(last); });
        refreshMode();
        refreshList();
        loadTokenFromSupabase();
    }

    public void setOnOpen(OnOpen o) { onOpen = o; }

    public void release() {
        ui.removeCallbacksAndMessages(null);
        if (busy) exec.shutdown(); else exec.shutdownNow();   // une séparation en cours va jusqu'au bout
    }

    public void refresh() { refreshList(); }

    private boolean choir() { return prefs.getBoolean("separ_choir", true); }

    private void refreshMode() {
        btnMode.setText(choir()
                ? "👥 Source : chœur → soprano seul (touchez pour : soliste)"
                : "🎤 Source : soliste → soprano seul (touchez pour : chœur)");
    }

    private void toast(String s) { android.widget.Toast.makeText(act, s, android.widget.Toast.LENGTH_LONG).show(); }

    // ------------------------------------------------------------ choix du morceau, clé MVSEP

    private void onPicked(Uri uri) {
        if (uri == null) return;
        songUri = uri;
        songName = displayName(uri);
        tvSong.setText("🎵 " + songName);
        tvResult.setVisibility(View.GONE);
        btnOpen.setVisibility(View.GONE);
        btnPdf.setVisibility(View.GONE);
        btnSave.setVisibility(View.GONE);
    }

    private String displayName(Uri uri) {
        String n = null;
        Cursor c = null;
        try {
            c = act.getContentResolver().query(uri, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null);
            if (c != null && c.moveToFirst()) n = c.getString(0);
        } catch (Exception ignored) {
        } finally {
            if (c != null) c.close();
        }
        if (n == null || n.trim().isEmpty()) {
            String p = uri.getLastPathSegment();
            n = p == null ? "chanson" : p;
        }
        return n;
    }

    private static String titleOf(String fileName) {
        int dot = fileName.lastIndexOf('.');
        String t = dot > 0 ? fileName.substring(0, dot) : fileName;
        return t.trim().isEmpty() ? "chanson" : t.trim();
    }

    /** Récupère la clé MVSEP dans Supabase au lancement, comme l'application de séparation. */
    private void loadTokenFromSupabase() {
        exec.submit(() -> {
            try {
                final String t = SupabaseConfig.fetchMvsepToken();
                if (!t.isEmpty() && !t.equals(prefs.getString("mvsep_token", ""))) {
                    prefs.edit().putString("mvsep_token", t).apply();
                }
            } catch (Exception ignored) {
                // hors ligne : on garde la clé déjà enregistrée
            }
        });
    }

    private void keyDialog() {
        LinearLayout box = new LinearLayout(act);
        box.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(16);
        box.setPadding(pad, pad / 2, pad, 0);
        TextView l1 = new TextView(act);
        l1.setText("Clé API MVSEP (mvsep.com/user-api)");
        final EditText key = new EditText(act);
        key.setSingleLine(true);
        key.setText(prefs.getString("mvsep_token", ""));
        TextView l2 = new TextView(act);
        l2.setText("Type de séparation (63 = chant, basse, batterie, guitare, piano · 30 = Ensemble All-In, plus lent mais plus propre)");
        final EditText type = new EditText(act);
        type.setSingleLine(true);
        type.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
        type.setText(prefs.getString("mvsep_type", "63"));
        box.addView(l1);
        box.addView(key);
        box.addView(l2);
        box.addView(type);
        new AlertDialog.Builder(act).setTitle("Réglages MVSEP").setView(box)
                .setPositiveButton("Enregistrer", (d, w) -> {
                    String t = type.getText().toString().trim();
                    prefs.edit().putString("mvsep_token", key.getText().toString().trim())
                            .putString("mvsep_type", t.isEmpty() ? "63" : t).apply();
                    toast("Réglages enregistrés");
                })
                .setNegativeButton("Annuler", null).show();
    }

    private int dp(int v) { return Math.round(v * act.getResources().getDisplayMetrics().density); }

    // ------------------------------------------------------------ travail en arrière-plan

    private void keepAlive(String text) {
        try {
            Intent i = new Intent(act, WorkService.class);
            i.putExtra("text", text);
            if (Build.VERSION.SDK_INT >= 26) act.startForegroundService(i); else act.startService(i);
        } catch (Throwable ignored) {
        }
    }

    private void releaseKeepAlive() {
        ui.postDelayed(() -> {
            if (busy) return;
            try { act.stopService(new Intent(act, WorkService.class)); } catch (Throwable ignored) { }
        }, 3000);
    }

    private volatile float pct = 0f;
    private volatile String status = "";

    private void live(float p, String s) {
        pct = p;
        status = s;
        ui.post(() -> {
            progress.setProgress(Math.round(pct));
            tvStatus.setText(status + " · " + Math.round(pct) + " %");
        });
        WorkService.update(act.getApplicationContext(), "Séparation · " + Math.round(p) + " % · " + s);
    }

    // ------------------------------------------------------------ séparation + analyse

    private void start() {
        if (busy) { toast("Une séparation est déjà en cours."); return; }
        if (songUri == null) { toast("Choisissez d'abord une chanson."); return; }
        final String token = prefs.getString("mvsep_token", "").trim();
        if (token.isEmpty()) {
            toast("Ajoutez d'abord votre clé MVSEP (bouton « Clé MVSEP »).");
            keyDialog();
            return;
        }
        if (Build.VERSION.SDK_INT >= 33
                && act.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            // facultatif : sans notification, la séparation tourne quand même
            act.requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, REQ_NOTIF);
        }
        final String st = prefs.getString("mvsep_type", "63").trim();
        final String sepType = st.isEmpty() ? "63" : st;
        final boolean choir = choir();
        final Uri song = songUri;
        final String title = titleOf(songName);

        busy = true;
        btnStart.setAlpha(0.5f);
        layoutProgress.setVisibility(View.VISIBLE);
        tvResult.setVisibility(View.GONE);
        btnOpen.setVisibility(View.GONE);
        btnPdf.setVisibility(View.GONE);
        btnSave.setVisibility(View.GONE);
        live(2f, "Préparation du fichier");
        keepAlive("Séparation en cours chez MVSEP");

        exec.execute(() -> {
            List<File> temps = new ArrayList<>();
            try {
                File in = copyToCache(song, "separ_input");
                temps.add(in);

                // MVSEP refuse tout ce qui n'est pas un vrai fichier audio : on vérifie le format réel
                File upload = in;
                String upName;
                String ext = AudioDecoder.sniffExt(in);
                if (ext == null || ext.equals("aac")) {
                    live(4f, "Conversion du fichier en WAV");
                    upload = new File(act.getCacheDir(), "separ_input.wav");
                    temps.add(upload);
                    try {
                        AudioDecoder.toWav(in, upload);
                    } catch (Exception conv) {
                        throw new Exception("Ce fichier n'est pas un audio lisible (" + conv.getMessage() + ")");
                    }
                    upName = "input.wav";
                } else {
                    upName = "input." + ext;
                }

                live(8f, "Envoi à MVSEP");
                String hash = null;
                // MVSEP n'accepte qu'un seul fichier en attente par compte : on patiente et on réessaie
                for (int attempt = 0; hash == null; attempt++) {
                    try {
                        hash = MvsepClient.create(token, upload, sepType, "", upName);
                    } catch (java.io.IOException e) {
                        String m = String.valueOf(e.getMessage());
                        if (m.contains("unprocessed file in queue") && attempt < 40) {
                            live(8f, "Une tâche précédente est encore en cours chez MVSEP, attente…");
                            Thread.sleep(15000);
                        } else {
                            String why = m.length() > 160 ? m.substring(0, 160) + "…" : m;
                            throw new Exception("Séparation impossible (" + why + "). Vérifiez la clé API et la connexion, puis réessayez.");
                        }
                    }
                }
                live(20f, "En file d'attente chez MVSEP");
                final int[] polls = {0};
                List<MvsepClient.Remote> files = MvsepClient.waitForResult(hash, s -> {
                    polls[0]++;
                    live(20f + 65f * (1f - (float) Math.exp(-polls[0] / 60.0)), s);
                });

                // seulement le chant : ni piano, ni basse, ni batterie, ni instrumental
                List<MvsepClient.Remote> vocal = new ArrayList<>();
                for (MvsepClient.Remote r : files) if (isVocal(r.name)) vocal.add(r);
                if (vocal.isEmpty()) {
                    for (MvsepClient.Remote r : files) if (isVocal(lastSegment(r.url))) vocal.add(r);
                }
                if (vocal.isEmpty()) {
                    StringBuilder names = new StringBuilder();
                    for (MvsepClient.Remote r : files) names.append(names.length() == 0 ? "" : ", ").append(r.name);
                    throw new Exception("MVSEP n'a pas renvoyé de piste de chant (pistes reçues : " + names
                            + "). Choisissez un type de séparation qui isole le chant (63 ou 30).");
                }

                // Si MVSEP fournit une piste Soprano nommée, elle est prioritaire.
                List<MvsepClient.Remote> namedSoprano = new ArrayList<>();
                for (MvsepClient.Remote remote : vocal) {
                    if ((remote.name + " " + lastSegment(remote.url)).toLowerCase(Locale.ROOT).contains("soprano"))
                        namedSoprano.add(remote);
                }
                if (!namedSoprano.isEmpty()) vocal = namedSoprano;
                List<PitchTranscriber.Note> notes = new ArrayList<>();
                double audioSeconds = 0;
                for (int i = 0; i < vocal.size(); i++) {
                    MvsepClient.Remote r = vocal.get(i);
                    live(85f + 5f * i / vocal.size(), "Téléchargement du chant");
                    File f = new File(act.getCacheDir(), "separ_voc_" + i);
                    temps.add(f);
                    MvsepClient.download(r.url, f);

                    final int idx = i, n = vocal.size();
                    live(90f + 8f * i / n, "Transcription du soprano et de ses silences");
                    float[] pcm = AudioDecoder.decodeMono(f, PitchTranscriber.SAMPLE_RATE);
                    PitchTranscriber.Progress p = pc -> live(90f + 8f * (idx + pc / 100f) / n, "Transcription du soprano et de ses silences");
                    List<PitchTranscriber.Note> res = PitchTranscriber.transcribeSoprano(
                            pcm, PitchTranscriber.SAMPLE_RATE, choir && namedSoprano.isEmpty(), p);
                    // Plusieurs sorties peuvent être des variantes du même chant, pas des voix à superposer.
                    if (res.size() > notes.size()) {
                        notes = res;
                        audioSeconds = pcm.length / (double) PitchTranscriber.SAMPLE_RATE;
                    }
                }
                if (notes.isEmpty()) throw new Exception("Aucune mélodie de soprano exploitable. Essayez une piste de soprano isolée.");

                // Licence IA active : l'IA cherche l'Alto, le Ténor et la Basse ; sinon (ou en cas de panne) cours local.
                SopranoAiHarmonizer.Proposer ai = null;
                if (LicenseManager.isActive(act)) {
                    final String aiKey = LicenseManager.key(act);
                    final String aiModel = LicenseManager.model(act);
                    ai = prompt -> SolfaAiReader.completeText(aiKey, aiModel, prompt);
                    live(99f, "IA : recherche de l'Alto, du Ténor et de la Basse");
                } else {
                    live(99f, "Cours d'harmonie : Alto · Ténor · Basse depuis le soprano");
                }
                VoiceSplitter.Result r = VoiceSplitter.fromSoprano(notes, audioSeconds, ai);
                if (r.totalNotes() == 0) throw new Exception("Aucune note exploitable dans le soprano.");

                SeparStore.Entry e = new SeparStore.Entry();
                e.title = title;
                e.date = System.currentTimeMillis();
                e.tonicPc = r.tonicPc;
                e.bpm = r.bpm;
                e.minor = r.minor;
                e.solo = r.solo;
                e.inferred = true;
                e.aiHarmony = r.aiHarmony;
                e.measures = r.measures;
                e.seconds = r.seconds;
                for (int v = 0; v < 4; v++) { e.voices[v] = r.texts[v]; e.counts[v] = r.counts[v]; }
                SeparStore.save(act, e);
                final int dropped = r.dropped;
                final String aiNote = aiSummary(r);
                live(100f, "Terminé");
                ui.post(() -> showResult(e, dropped, aiNote));
            } catch (Throwable t) {
                final String msg = String.valueOf(t.getMessage());
                ui.post(() -> {
                    layoutProgress.setVisibility(View.GONE);
                    tvResult.setVisibility(View.VISIBLE);
                    tvResult.setTextColor(act.getResources().getColor(R.color.error_red));
                    tvResult.setText("❌ " + msg);
                });
            } finally {
                for (File f : temps) { //noinspection ResultOfMethodCallIgnored
                    f.delete();
                }
                busy = false;
                ui.post(() -> btnStart.setAlpha(1f));
                releaseKeepAlive();
            }
        });
    }

    private static boolean isVocal(String raw) {
        String l = raw == null ? "" : raw.toLowerCase(Locale.ROOT);
        if (l.contains("instrum") || l.contains("no vocal") || l.contains("no_vocal") || l.contains("novocal")
                || l.contains("karaoke") || l.contains("minus")) return false;
        return l.contains("vocal") || l.contains("voice") || l.contains("voix") || l.contains("chant")
                || l.contains("choir") || l.contains("sing") || l.contains("soprano");
    }

    private static String lastSegment(String url) {
        if (url == null) return "";
        int q = url.indexOf('?');
        String u = q >= 0 ? url.substring(0, q) : url;
        int s = u.lastIndexOf('/');
        return s >= 0 ? u.substring(s + 1) : u;
    }

    private File copyToCache(Uri uri, String name) throws Exception {
        File out = new File(act.getCacheDir(), name);
        InputStream in = act.getContentResolver().openInputStream(uri);
        if (in == null) throw new Exception("Impossible d'ouvrir ce fichier.");
        FileOutputStream os = new FileOutputStream(out);
        try {
            byte[] b = new byte[65536];
            int r;
            while ((r = in.read(b)) > 0) os.write(b, 0, r);
        } finally {
            os.close();
            in.close();
        }
        return out;
    }

    // ------------------------------------------------------------ résultat

    static String describe(SeparStore.Entry e) {
        String key = SolfaParser.TONIC_NAMES[e.tonicPc];
        return "Do = " + key + (e.minor ? " (chanson en mineur : La mineur relatif)" : "") + " · tempo " + e.bpm
                + " · " + e.measures + " mesures · " + e.total() + " notes";
    }

    /** Phrase d'information sur ce que l'IA a réellement fait (vide si la licence IA n'est pas active). */
    private static String aiSummary(VoiceSplitter.Result r) {
        if (r.aiNotes + r.localNotes == 0 && r.aiError.isEmpty()) return "";
        if (r.aiHarmony && r.localNotes == 0) return "🤖 Alto, Ténor et Basse trouvés par l'IA (" + r.aiNotes + " accords vérifiés).\n";
        if (r.aiHarmony) return "🤖 Alto, Ténor et Basse trouvés par l'IA pour " + r.aiNotes + " notes ; "
                + r.localNotes + " notes complétées par le cours d'harmonie local (réponse de l'IA refusée par les règles de tessiture).\n";
        return r.aiError.isEmpty() ? "" : "⚠️ L'IA n'a pas pu proposer les voix (" + r.aiError + ") : cours d'harmonie local utilisé.\n";
    }

    private void showResult(SeparStore.Entry e, int dropped, String aiNote) {
        last = e;
        layoutProgress.setVisibility(View.GONE);
        StringBuilder sb = new StringBuilder();
        sb.append("✅ « ").append(e.title).append(" » : solfège trouvé et envoyé à Import\n");
        sb.append(describe(e)).append('\n');
        if (e.inferred) sb.append("Soprano transcrit ; Alto, Ténor et Basse proposés par ")
                .append(e.aiHarmony ? "l'IA" : "le cours d'harmonie").append(".\n")
                .append("Ces trois voix sont une harmonisation, pas les parties originales retrouvées dans l'audio.\n")
                .append(aiNote == null ? "" : aiNote);
        if (e.solo) sb.append("Une seule voix chante : tout est confié à ").append(ScoreModel.VOICE_NAMES[mainVoice(e)]).append(".\n");
        for (int v = 0; v < 4; v++) {
            sb.append('\n').append(ScoreModel.VOICE_FEMALE[v] ? "👩 " : "👨 ").append(ScoreModel.VOICE_NAMES[v]).append(" : ");
            if (e.counts[v] == 0) { sb.append("absente"); continue; }
            sb.append(e.counts[v]).append(" notes").append(e.inferred && v > 0 ? " (proposées)\n" : "\n");
            String first = e.voices[v].split("\n")[0];
            sb.append(first.length() > 70 ? first.substring(0, 70) + "…" : first);
        }
        if (dropped > 0) sb.append("\n\n").append(dropped).append(" notes écartées (plus de 4 voix en même temps).");
        sb.append("\n\nDans l'onglet Import, touchez « Import de la séparation analysée » pour lire toutes les parties, ou enregistrez les voix en PDF ou sauvez la séparation pour la relire hors ligne.");
        tvResult.setTextColor(act.getResources().getColor(R.color.text_dark));
        tvResult.setText(sb.toString());
        tvResult.setVisibility(View.VISIBLE);
        btnOpen.setVisibility(View.VISIBLE);
        btnPdf.setVisibility(View.VISIBLE);
        btnSave.setVisibility(View.VISIBLE);
        refreshList();
    }

    private static int mainVoice(SeparStore.Entry e) {
        for (int v = 0; v < 4; v++) if (e.counts[v] > 0) return v;
        return 0;
    }

    // ------------------------------------------------------------ liste des chansons déjà séparées

    private void refreshList() {
        list.removeAllViews();
        List<SeparStore.Entry> all = SeparStore.list(act);
        if (all.isEmpty()) {
            TextView t = new TextView(act);
            t.setText("Aucune chanson séparée pour le moment.");
            t.setTextColor(act.getResources().getColor(R.color.text_muted));
            t.setTextSize(13);
            list.addView(t);
            return;
        }
        for (final SeparStore.Entry e : all) {
            TextView t = new TextView(act);
            t.setText("🎼 " + e.title + "\n" + describe(e));
            t.setTextSize(13);
            t.setTextColor(act.getResources().getColor(R.color.text_dark));
            t.setGravity(Gravity.CENTER_VERTICAL);
            t.setBackgroundResource(R.drawable.btn_soft);
            t.setPadding(dp(12), dp(10), dp(12), dp(10));
            t.setClickable(true);
            t.setFocusable(true);
            t.setOnClickListener(v -> new AlertDialog.Builder(act).setTitle(e.title)
                    .setItems(new String[]{"Ouvrir dans Import", "Enregistrer en PDF", "Sauver dans le dossier (hors ligne)", "Supprimer"}, (d, which) -> {
                        if (which == 0) {
                            last = e;
                            if (onOpen != null) onOpen.open(e);
                        } else if (which == 1) {
                            last = e;
                            pdfDialog(e);
                        } else if (which == 2) {
                            last = e;
                            saveDialog(e);
                        } else {
                            new AlertDialog.Builder(act).setTitle("Supprimer « " + e.title + " » ?")
                                    .setMessage("La séparation sera aussi effacée du dossier SolfegeMaster/separations.")
                                    .setNegativeButton("Annuler", null)
                                    .setPositiveButton("Supprimer", (d2, w2) -> {
                                        SeparStore.delete(act, e.title);
                                        refreshList();
                                    }).show();
                        }
                    }).show());
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            lp.topMargin = dp(8);
            list.addView(t, lp);
        }
    }

    // ------------------------------------------------------------ sauver la séparation (hors ligne)

    /** Demande un nom, puis range la séparation dans SolfegeMaster/separations pour la relire sans connexion. */
    private void saveDialog(final SeparStore.Entry e) {
        final EditText name = new EditText(act);
        name.setText(e.title);
        name.setSingleLine(true);
        name.setHint("Nom de la séparation");
        LinearLayout box = new LinearLayout(act);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(8), dp(20), dp(8));
        box.addView(label("Nom"));
        box.addView(name);
        new AlertDialog.Builder(act)
                .setTitle("💾 Sauver la séparation")
                .setMessage("Les 4 voix, la tonalité et le tempo sont rangés dans le dossier SolfegeMaster/separations. "
                        + "Elles se rouvrent ensuite dans Import sans connexion. Un même nom remplace la version précédente.")
                .setView(box)
                .setNegativeButton("Annuler", null)
                .setPositiveButton("Sauver", (d, w) -> {
                    try {
                        String where = SeparStore.saveToFolder(act, e, name.getText().toString());
                        refreshList();
                        toast("✅ Séparation sauvée : " + where);
                    } catch (Exception ex) {
                        toast("❌ Sauvegarde impossible : " + ex.getMessage());
                        if (!AppFolder.hasAccess(act)) AppFolder.requestAccess(act);
                    }
                }).show();
    }

    // ------------------------------------------------------------ enregistrement en PDF

    /** Choix du titre, de la forme (solfège ou portées avec clés) et des voix, puis création du PDF. */
    private void pdfDialog(final SeparStore.Entry e) {
        final EditText title = new EditText(act);
        title.setText(e.title);
        title.setSingleLine(true);
        title.setHint("Nom du PDF");

        final RadioGroup shape = new RadioGroup(act);
        String[] names = {
                "Portées : Soprano et Alto en clé de Sol, Ténor et Basse en clé de Fa",
                "Solfège chiffré : les 4 voix l'une sous l'autre",
                "Solfège chiffré : une voix par page, en gros caractères"};
        int[] layouts = {SeparPdf.LAYOUT_STAFF, SeparPdf.LAYOUT_TOGETHER, SeparPdf.LAYOUT_ONE_PER_PAGE};
        final int saved = prefs.getInt("separ_pdf_layout", SeparPdf.LAYOUT_STAFF);
        final RadioButton[] rb = new RadioButton[3];
        for (int i = 0; i < 3; i++) {
            rb[i] = new RadioButton(act);
            rb[i].setId(View.generateViewId());
            rb[i].setText(names[i]);
            rb[i].setTextSize(13);
            shape.addView(rb[i]);
            if (layouts[i] == saved) rb[i].setChecked(true);
        }
        if (shape.getCheckedRadioButtonId() == -1) rb[0].setChecked(true);

        final CheckBox[] cb = new CheckBox[4];
        LinearLayout voicesRow = new LinearLayout(act);
        voicesRow.setOrientation(LinearLayout.VERTICAL);
        for (int v = 0; v < 4; v++) {
            cb[v] = new CheckBox(act);
            cb[v].setText(ScoreModel.VOICE_NAMES[v] + (e.counts[v] == 0 ? " (absente)" : " (" + e.counts[v] + " notes)"));
            cb[v].setTextSize(13);
            cb[v].setEnabled(e.counts[v] > 0);
            cb[v].setChecked(e.counts[v] > 0);
            voicesRow.addView(cb[v]);
        }
        final CheckBox info = new CheckBox(act);
        info.setText("Écrire la tonalité, le tempo et le nombre de mesures");
        info.setTextSize(13);
        info.setChecked(true);

        LinearLayout box = new LinearLayout(act);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(8), dp(20), dp(8));
        box.addView(label("Nom du PDF (titre et nom du fichier)"));
        box.addView(title);
        box.addView(label("Forme"));
        box.addView(shape);
        box.addView(label("Voix à mettre dans le PDF"));
        box.addView(voicesRow);
        box.addView(info);
        ScrollView sv = new ScrollView(act);
        sv.addView(box);

        new AlertDialog.Builder(act)
                .setTitle("📄 Enregistrer en PDF")
                .setView(sv)
                .setNegativeButton("Annuler", null)
                .setPositiveButton("Enregistrer", (d, w) -> {
                    final SeparPdf.Options o = new SeparPdf.Options();
                    o.title = title.getText().toString().trim();
                    int checked = shape.getCheckedRadioButtonId();
                    o.layout = checked == rb[1].getId() ? SeparPdf.LAYOUT_TOGETHER
                            : checked == rb[2].getId() ? SeparPdf.LAYOUT_ONE_PER_PAGE : SeparPdf.LAYOUT_STAFF;
                    for (int v = 0; v < 4; v++) o.voices[v] = cb[v].isChecked();
                    o.showInfo = info.isChecked();
                    prefs.edit().putInt("separ_pdf_layout", o.layout).apply();
                    toast("Création du PDF…");
                    new Thread(() -> {
                        try {
                            final SeparPdf.Saved sv2 = SeparPdf.export(act, e, o);
                            ui.post(() -> pdfDone(sv2));
                        } catch (Throwable t) {
                            final String msg = String.valueOf(t.getMessage());
                            ui.post(() -> toast("❌ PDF impossible : " + msg));
                        }
                    }).start();
                }).show();
    }

    private TextView label(String s) {
        TextView t = new TextView(act);
        t.setText(s);
        t.setTextSize(13);
        t.setTypeface(null, android.graphics.Typeface.BOLD);
        t.setTextColor(act.getResources().getColor(R.color.text_dark));
        t.setPadding(0, dp(10), 0, dp(2));
        return t;
    }

    private void pdfDone(final SeparPdf.Saved saved) {
        AlertDialog.Builder b = new AlertDialog.Builder(act)
                .setTitle("✅ PDF enregistré")
                .setMessage("Enregistré sous :\n" + saved.where)
                .setNegativeButton("Fermer", null);
        if (saved.uri != null) {
            b.setPositiveButton("Ouvrir", (d, w) -> {
                try {
                    Intent i = new Intent(Intent.ACTION_VIEW);
                    i.setDataAndType(saved.uri, "application/pdf");
                    i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
                    act.startActivity(i);
                } catch (Exception ex) {
                    toast("Aucune appli pour lire les PDF : ouvrez le fichier depuis Téléchargements.");
                }
            });
        }
        b.show();
    }
}
