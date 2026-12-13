package fr.atelier.depotvente;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Color;
import java.io.*;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.LocalDate;
import java.util.*;
import org.json.*;

/**
 * Les données de l'appli Dépôt-vente (le même fichier JSON que l'appli web, dans le Drive de la créatrice).
 * Le widget garde une copie, et met de côté ses propres ventes (« attente ») jusqu'à les avoir envoyées.
 * Chaque élément porte un id et une date de modification (maj) : on fusionne sans rien écraser.
 */
class Donnees {
    static final String URL_APPLI = "https://matthieuganush.github.io/depot-vente/";
    private static final String DRIVE = "https://www.googleapis.com/drive/v3/files";
    private static final Object ATTENTE = new Object(), SYNCHRO = new Object();

    static SharedPreferences prefs(Context c) { return c.getSharedPreferences("depot", 0); }
    private static File cache(Context c) { return new File(c.getFilesDir(), "donnees.json"); }

    static boolean connecte(Context c) { return !prefs(c).getString("refresh", "").isEmpty(); }

    // ---------- lecture -----------------------------------------------------------------------
    static JSONObject lireCache(Context c) {
        try { return new JSONObject(new String(Files.readAllBytes(cache(c).toPath()), StandardCharsets.UTF_8)); }
        catch (Exception e) { return null; }
    }

    static JSONObject attente(Context c) {
        try { return new JSONObject(prefs(c).getString("attente", "{}")); } catch (JSONException e) { return new JSONObject(); }
    }

    /** Ce qu'on affiche : la dernière copie du Drive, plus ce qui n'est pas encore envoyé. */
    static JSONObject lire(Context c) {
        JSONObject d = lireCache(c);
        if (d == null) return null;
        try { return fusion(d, new JSONObject().put("mouvements", attente(c))); } catch (JSONException e) { return d; }
    }

    static JSONObject fusion(JSONObject a, JSONObject b) throws JSONException {
        JSONObject r = new JSONObject(a.toString());
        JSONObject pa = a.optJSONObject("profil"), pb = b.optJSONObject("profil");
        if (pb != null && (pa == null || pb.optLong("maj") > pa.optLong("maj"))) r.put("profil", pb);
        for (String k : new String[]{"boutiques", "modeles", "mouvements", "factures"}) {
            JSONObject ra = r.optJSONObject(k);
            if (ra == null) { ra = new JSONObject(); r.put(k, ra); }
            JSONObject xb = b.optJSONObject(k);
            if (xb == null) continue;
            for (Iterator<String> it = xb.keys(); it.hasNext(); ) {
                String id = it.next();
                JSONObject x = xb.optJSONObject(id), y = ra.optJSONObject(id);
                if (x != null && (y == null || x.optLong("maj") > y.optLong("maj"))) ra.put(id, x);
            }
        }
        JSONObject cb = b.optJSONObject("compteurs");
        if (cb != null) {
            JSONObject ca = r.optJSONObject("compteurs");
            if (ca == null) { ca = new JSONObject(); r.put("compteurs", ca); }
            for (Iterator<String> it = cb.keys(); it.hasNext(); ) { String an = it.next(); ca.put(an, Math.max(ca.optInt(an), cb.optInt(an))); }
        }
        return r;
    }

    // ---------- ce que le widget écrit ---------------------------------------------------------------
    private static final Random HASARD = new Random();
    private static long dernierCree = 0;

    static String ajouterVente(Context c, String boutique, String modele) {
        JSONObject d = lire(c);
        JSONObject m = d == null ? null : d.optJSONObject("modeles").optJSONObject(modele);
        if (m == null) return null;
        synchronized (ATTENTE) {
            try {
                long t = System.currentTimeMillis();
                dernierCree = Math.max(t, dernierCree + 1);
                String id = Long.toString(t, 36) + Long.toString(Math.abs(HASARD.nextLong()) % 2176782336L, 36);
                JSONObject v = new JSONObject().put("id", id).put("cree", dernierCree).put("maj", t).put("boutique", boutique)
                    .put("modele", modele).put("type", "vente").put("qte", 1).put("date", LocalDate.now().toString())
                    .put("pu", m.optDouble("prix", 0)).put("note", "widget");
                JSONObject a = attente(c);
                a.put(id, v);
                prefs(c).edit().putString("attente", a.toString()).putString("dernier", id).putLong("dernierQuand", t).commit();
                return id;
            } catch (JSONException e) { return null; }
        }
    }

    /** Annule une vente faite depuis le widget (envoyée ou pas : elle est marquée supprimée). */
    static void annuler(Context c, String id) {
        synchronized (ATTENTE) {
            try {
                JSONObject a = attente(c), v = a.optJSONObject(id);
                if (v == null) {
                    JSONObject d = lire(c);
                    JSONObject x = d == null ? null : d.optJSONObject("mouvements").optJSONObject(id);
                    if (x == null) return;
                    v = new JSONObject(x.toString());
                }
                v.put("supprime", true).put("maj", System.currentTimeMillis());
                a.put(id, v);
                prefs(c).edit().putString("attente", a.toString()).remove("dernier").commit();
            } catch (JSONException e) { /* rien */ }
        }
    }

    // ---------- échange avec le Drive ---------------------------------------------------------------
    static class Souci extends Exception { Souci(String m) { super(m); } }

    static void synchroniser(Context c) throws Exception {
        synchronized (SYNCHRO) {
            String jeton = Google.jeton(c);
            SharedPreferences p = prefs(c);
            String fid = p.getString("fichier", "");
            if (fid.isEmpty()) {
                String q = "appProperties has { key='depotVente' and value='donnees' } and trashed=false";
                JSONArray fs = new JSONObject(appel("GET", DRIVE + "?fields=files(id)&q=" + URLEncoder.encode(q, "UTF-8"), jeton, null)).getJSONArray("files");
                if (fs.length() == 0) throw new Souci("ouvre d'abord l'appli Dépôt-vente avec le même compte Google");
                fid = fs.getJSONObject(0).getString("id");
                p.edit().putString("fichier", fid).apply();
            }
            for (int essai = 0; essai < 3; essai++) {
                String version;
                JSONObject distant;
                try {
                    version = new JSONObject(appel("GET", DRIVE + "/" + fid + "?fields=version", jeton, null)).getString("version");
                    distant = new JSONObject(appel("GET", DRIVE + "/" + fid + "?alt=media", jeton, null));
                } catch (FileNotFoundException e) { p.edit().remove("fichier").apply(); throw new Souci("fichier introuvable, réessaie"); }
                JSONObject a = attente(c);
                if (a.length() == 0) { ecrireCache(c, distant.toString()); break; }
                JSONObject tout = fusion(distant, new JSONObject().put("mouvements", a));
                // quelqu'un a écrit entre-temps (l'appli sur l'ordinateur) : on recommence avec sa version
                String v2 = new JSONObject(appel("GET", DRIVE + "/" + fid + "?fields=version", jeton, null)).getString("version");
                if (!v2.equals(version)) continue;
                appel("PATCH", "https://www.googleapis.com/upload/drive/v3/files/" + fid + "?uploadType=media&fields=version", jeton, tout.toString());
                synchronized (ATTENTE) {  // on retire ce qui est parti (sauf si ça a changé pendant l'envoi)
                    JSONObject a2 = attente(c);
                    for (Iterator<String> it = a.keys(); it.hasNext(); ) {
                        String id = it.next();
                        JSONObject x = a2.optJSONObject(id);
                        if (x != null && x.optLong("maj") == a.getJSONObject(id).optLong("maj")) a2.remove(id);
                    }
                    p.edit().putString("attente", a2.toString()).commit();
                }
                ecrireCache(c, tout.toString());
                break;
            }
            p.edit().putLong("recu", System.currentTimeMillis()).putString("souci", "").apply();
        }
    }

    private static void ecrireCache(Context c, String texte) throws IOException {
        File neuf = new File(c.getFilesDir(), "donnees.neuf");
        Files.write(neuf.toPath(), texte.getBytes(StandardCharsets.UTF_8));
        if (!neuf.renameTo(cache(c))) throw new IOException("écriture impossible");
    }

    static String appel(String methode, String url, String jeton, String corps) throws IOException {
        HttpURLConnection h = (HttpURLConnection) new URL(url).openConnection();
        h.setConnectTimeout(20000);
        h.setReadTimeout(30000);
        if (jeton != null) h.setRequestProperty("Authorization", "Bearer " + jeton);
        if (methode.equals("PATCH")) { h.setRequestMethod("POST"); h.setRequestProperty("X-HTTP-Method-Override", "PATCH"); }
        else h.setRequestMethod(methode);
        try {
            if (corps != null) {
                h.setDoOutput(true);
                h.setRequestProperty("Content-Type", corps.startsWith("{") ? "application/json; charset=UTF-8" : "application/x-www-form-urlencoded");
                h.getOutputStream().write(corps.getBytes(StandardCharsets.UTF_8));
            }
            int code = h.getResponseCode();
            if (code == 404) throw new FileNotFoundException(url);
            if (code == 401) { Google.oublierJeton(); throw new IOException("jeton refusé"); }
            if (code >= 300) throw new IOException("réponse " + code + " " + tout(h.getErrorStream()));
            return tout(h.getInputStream());
        } finally { h.disconnect(); }
    }

    static String tout(InputStream i) throws IOException {
        if (i == null) return "";
        try (InputStream f = i) {
            ByteArrayOutputStream o = new ByteArrayOutputStream();
            byte[] b = new byte[8192];
            for (int n; (n = f.read(b)) > 0; ) o.write(b, 0, n);
            return o.toString("UTF-8");
        }
    }

    // ---------- calculs (les mêmes que l'appli web) ------------------------------------------------------
    static class Ligne { String id, nom, couleur; int teinte, depose, vendu, reste, nonFact; }
    static class Etat { String boutique = "", nomBoutique = ""; int nbBoutiques; List<Ligne> lignes = new ArrayList<>(); double aFacturer; int nonFact, enBoutique; }

    private static List<JSONObject> actifs(JSONObject coll) {
        List<JSONObject> r = new ArrayList<>();
        if (coll == null) return r;
        for (Iterator<String> it = coll.keys(); it.hasNext(); ) { JSONObject x = coll.optJSONObject(it.next()); if (x != null && !x.optBoolean("supprime")) r.add(x); }
        return r;
    }

    private static List<JSONObject> parDate(JSONArray cs) {
        List<JSONObject> r = new ArrayList<>();
        for (int k = 0; cs != null && k < cs.length(); k++) if (cs.optJSONObject(k) != null) r.add(cs.optJSONObject(k));
        r.sort(Comparator.comparing(x -> x.optString("depuis")));
        return r;
    }

    private static JSONObject condDefaut(JSONObject b) {
        if (b == null) return null;
        if (b.has("cond")) return b.optJSONObject("cond");
        List<JSONObject> cs = parDate(b.optJSONArray("conditions"));
        return cs.isEmpty() ? null : cs.get(cs.size() - 1);
    }

    private static JSONObject condDepot(JSONObject b, JSONObject dm) {
        if (dm.has("cond")) return dm.optJSONObject("cond");
        JSONObject c = null;
        for (JSONObject x : parDate(b == null ? null : b.optJSONArray("conditions"))) if (c == null || x.optString("depuis").compareTo(dm.optString("date")) <= 0) c = x;
        return c;
    }

    private static double arrondi(double x) { return Math.round(x * 100) / 100.0; }

    private static double partDe(JSONObject c, double pu) {
        if (c == null) return arrondi(pu);
        return c.optString("type").equals("fixe") ? arrondi(c.optDouble("montant")) : arrondi(pu * (1 - c.optDouble("taux") / 100));
    }

    static Etat etat(JSONObject d, String choix) {
        Etat e = new Etat();
        if (d == null) return e;
        List<JSONObject> bs = actifs(d.optJSONObject("boutiques"));
        bs.sort(Comparator.comparing(x -> x.optString("nom")));
        e.nbBoutiques = bs.size();
        if (bs.isEmpty()) return e;
        JSONObject b = bs.get(0);
        for (JSONObject x : bs) if (x.optString("id").equals(choix)) b = x;
        e.boutique = b.optString("id");
        e.nomBoutique = b.optString("nom");

        Set<String> factures = new HashSet<>();
        for (JSONObject f : actifs(d.optJSONObject("factures"))) {
            if (f.optBoolean("annulee")) continue;
            JSONArray ids = f.optJSONArray("mouvements");
            for (int k = 0; ids != null && k < ids.length(); k++) factures.add(ids.optString(k));
        }
        List<JSONObject> ms = new ArrayList<>();
        for (JSONObject m : actifs(d.optJSONObject("mouvements"))) if (m.optString("boutique").equals(e.boutique)) ms.add(m);
        ms.sort(Comparator.comparing((JSONObject m) -> m.optString("date")).thenComparingLong(m -> m.optLong("cree")));

        // premier déposé, premier vendu : une vente prend les conditions du plus ancien dépôt qui a encore des pièces
        Map<String, List<Object[]>> lots = new HashMap<>();
        Map<String, Ligne> lignes = new HashMap<>();
        JSONObject modeles = d.optJSONObject("modeles");
        for (JSONObject m : ms) {
            String mid = m.optString("modele");
            Ligne l = lignes.computeIfAbsent(mid, k -> new Ligne());
            List<Object[]> file = lots.computeIfAbsent(mid, k -> new ArrayList<>());
            int qte = m.optInt("qte");
            String type = m.optString("type");
            if (type.equals("depot")) { l.depose += qte; file.add(new Object[]{qte, condDepot(b, m)}); continue; }
            if (type.equals("retour")) l.depose -= qte;
            if (type.equals("vente")) l.vendu += qte;
            JSONObject mo = modeles == null ? null : modeles.optJSONObject(mid);
            double pu = m.has("pu") ? m.optDouble("pu") : mo == null ? 0 : mo.optDouble("prix");
            double part = 0;
            int n = qte;
            for (Object[] lot : file) {
                if (n == 0) break;
                int k = Math.min(n, (Integer) lot[0]);
                if (k > 0) { lot[0] = (Integer) lot[0] - k; n -= k; part += k * partDe((JSONObject) lot[1], pu); }
            }
            if (n > 0) part += n * partDe(condDefaut(b), pu);
            if (type.equals("vente") && !factures.contains(m.optString("id"))) { e.aFacturer += part; e.nonFact += qte; l.nonFact += qte; }
        }
        for (Map.Entry<String, Ligne> x : lignes.entrySet()) {
            Ligne l = x.getValue();
            JSONObject mo = modeles == null ? null : modeles.optJSONObject(x.getKey());
            if (mo == null || mo.optBoolean("supprime") || (l.depose <= 0 && l.vendu <= 0)) continue;
            l.id = x.getKey();
            l.nom = mo.optString("nom");
            l.couleur = mo.optString("couleur");
            try { l.teinte = Color.parseColor(mo.optString("teinte", "#a15b2a")); } catch (Exception ex) { l.teinte = 0xFFA15B2A; }
            l.reste = l.depose - l.vendu;
            e.enBoutique += Math.max(0, l.reste);
            e.lignes.add(l);
        }
        e.lignes.sort((x, y) -> x.reste > 0 != y.reste > 0 ? (x.reste > 0 ? -1 : 1)
            : x.nom.compareToIgnoreCase(y.nom) != 0 ? x.nom.compareToIgnoreCase(y.nom) : x.couleur.compareToIgnoreCase(y.couleur));
        e.aFacturer = arrondi(e.aFacturer);
        return e;
    }

    /** La boutique suivante (le widget n'en montre qu'une à la fois). */
    static String boutiqueSuivante(JSONObject d, String actuelle) {
        List<JSONObject> bs = actifs(d == null ? null : d.optJSONObject("boutiques"));
        bs.sort(Comparator.comparing(x -> x.optString("nom")));
        for (int k = 0; k < bs.size(); k++) if (bs.get(k).optString("id").equals(actuelle)) return bs.get((k + 1) % bs.size()).optString("id");
        return bs.isEmpty() ? "" : bs.get(0).optString("id");
    }
}
