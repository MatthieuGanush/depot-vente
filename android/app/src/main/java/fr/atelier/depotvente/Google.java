package fr.atelier.depotvente;

import android.app.Activity;
import android.content.*;
import android.net.Uri;
import android.util.Base64;
import android.util.Log;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import org.json.JSONObject;

/**
 * Connexion au compte Google de la créatrice : une seule fois, dans Chrome. Google renvoie vers un petit
 * serveur ouvert par l'appli sur le téléphone lui-même (127.0.0.1), puis l'appli garde un jeton de longue durée.
 * Accès demandé : seulement les fichiers de l'appli Dépôt-vente (drive.file), pas tout le Drive.
 */
class Google {
    private static final String SCOPE = "https://www.googleapis.com/auth/drive.file openid email";
    private static String acces = "";
    private static long expire = 0;

    static boolean identifiantsPresents(Context c) { try { client(c); return true; } catch (Exception e) { return false; } }

    private static JSONObject client(Context c) throws Exception {
        try (InputStream i = c.getAssets().open("client.json")) { return new JSONObject(Donnees.tout(i)); }
    }

    static void oublierJeton() { acces = ""; expire = 0; }

    /** Jeton d'accès valable (renouvelé avec le jeton de longue durée). */
    static synchronized String jeton(Context c) throws Exception {
        if (!acces.isEmpty() && System.currentTimeMillis() < expire - 60_000) return acces;
        String refresh = Donnees.prefs(c).getString("refresh", "");
        if (refresh.isEmpty()) throw new Donnees.Souci("pas connecté : ouvre l'appli du widget");
        JSONObject cl = client(c);
        String corps = "grant_type=refresh_token&client_id=" + enc(cl.getString("client_id")) + "&client_secret=" + enc(cl.getString("client_secret"))
            + "&refresh_token=" + enc(refresh);
        JSONObject r;
        try { r = new JSONObject(Donnees.appel("POST", "https://oauth2.googleapis.com/token", null, corps)); }
        catch (IOException e) {
            if (String.valueOf(e.getMessage()).contains("invalid_grant")) {
                Donnees.prefs(c).edit().remove("refresh").apply();
                throw new Donnees.Souci("connexion Google expirée : ouvre l'appli du widget");
            }
            throw e;
        }
        acces = r.getString("access_token");
        expire = System.currentTimeMillis() + r.optLong("expires_in", 3600) * 1000;
        return acces;
    }

    private static String enc(String s) throws UnsupportedEncodingException { return URLEncoder.encode(s, "UTF-8"); }
    private static String b64(byte[] b) { return Base64.encodeToString(b, Base64.URL_SAFE | Base64.NO_PADDING | Base64.NO_WRAP); }

    private static ServerSocket serveur;

    /** Ouvre Chrome sur la page de connexion Google ; la réponse arrive sur le petit serveur local. */
    static void connecter(Activity a) {
        new Thread(() -> {
            try {
                JSONObject cl = client(a);
                byte[] alea = new byte[48];
                new SecureRandom().nextBytes(alea);
                String verif = b64(alea);
                String defi = b64(MessageDigest.getInstance("SHA-256").digest(verif.getBytes(StandardCharsets.US_ASCII)));
                synchronized (Google.class) { if (serveur != null) try { serveur.close(); } catch (IOException e) { /* */ } }
                ServerSocket ss = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"));
                synchronized (Google.class) { serveur = ss; }
                String retour = "http://127.0.0.1:" + ss.getLocalPort();
                String url = "https://accounts.google.com/o/oauth2/v2/auth?response_type=code&access_type=offline&prompt=consent"
                    + "&client_id=" + enc(cl.getString("client_id")) + "&redirect_uri=" + enc(retour) + "&scope=" + enc(SCOPE)
                    + "&code_challenge=" + defi + "&code_challenge_method=S256";
                a.runOnUiThread(() -> a.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url))));
                Donnees.prefs(a).edit().putString("etatConnexion", "en cours").apply();
                attendre(a.getApplicationContext(), ss, cl, verif, retour);
            } catch (Exception e) {
                Log.w("DepotVente", "connexion", e);
                Donnees.prefs(a).edit().putString("etatConnexion", "échec : " + e.getMessage()).apply();
            }
        }).start();
    }

    private static void attendre(Context c, ServerSocket ss, JSONObject cl, String verif, String retour) throws Exception {
        ss.setSoTimeout(15 * 60_000);
        String code = null, erreur = null;
        try (ServerSocket s0 = ss; Socket s = ss.accept()) {
            BufferedReader l = new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8));
            String ligne = l.readLine();  // GET /?code=…&scope=… HTTP/1.1
            Uri u = Uri.parse("http://x" + (ligne == null ? "/" : ligne.split(" ")[1]));
            code = u.getQueryParameter("code");
            erreur = u.getQueryParameter("error");
            String lien = "intent://connexion#Intent;scheme=depotvente;package=" + c.getPackageName() + ";end";
            String page = "<!doctype html><meta charset=utf-8><meta name=viewport content='width=device-width'>"
                + "<body style='font:18px system-ui;padding:40px 24px;background:#f5efe6;color:#2b241f;text-align:center'>"
                + (code != null ? "<h2>C'est fait&nbsp;!</h2><p>Le widget est relié à ton Google Drive.</p>"
                                : "<h2>Pas connecté</h2><p>" + (erreur == null ? "" : erreur) + "</p>")
                + "<p><a href='" + lien + "' style='display:inline-block;margin-top:20px;padding:14px 22px;border-radius:12px;background:#9a5629;color:#fff;text-decoration:none;font-weight:600'>Revenir à l'appli</a></p>";
            byte[] o = page.getBytes(StandardCharsets.UTF_8);
            OutputStream out = s.getOutputStream();
            out.write(("HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=utf-8\r\nContent-Length: " + o.length + "\r\nConnection: close\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
            out.write(o);
            out.flush();
        }
        if (code == null) { Donnees.prefs(c).edit().putString("etatConnexion", "annulée" + (erreur == null ? "" : " (" + erreur + ")")).apply(); return; }
        // L'échange se fait au retour dans l'appli : en arrière-plan (derrière Chrome),
        // certains téléphones coupent Internet aux applis.
        Donnees.prefs(c).edit().putString("etatConnexion", "presque").putString("code", code).putString("verif", verif)
            .putString("retour", retour).putLong("codeQuand", System.currentTimeMillis()).commit();
        try { finir(c); } catch (Exception e) { Log.i("DepotVente", "échange remis au retour dans l'appli : " + e.getMessage()); }
    }

    /** Termine la connexion si un code attend (appelé au retour dans l'appli). */
    static synchronized void finir(Context c) throws Exception {
        SharedPreferences p = Donnees.prefs(c);
        String code = p.getString("code", ""), verif = p.getString("verif", ""), retour = p.getString("retour", "");
        if (code.isEmpty()) return;
        if (System.currentTimeMillis() - p.getLong("codeQuand", 0) > 9 * 60_000L) {
            p.edit().remove("code").putString("etatConnexion", "trop longue : recommence").apply();
            return;
        }
        JSONObject cl = client(c);
        String corps = "grant_type=authorization_code&code=" + enc(code) + "&code_verifier=" + verif + "&redirect_uri=" + enc(retour)
            + "&client_id=" + enc(cl.getString("client_id")) + "&client_secret=" + enc(cl.getString("client_secret"));
        JSONObject r = new JSONObject(Donnees.appel("POST", "https://oauth2.googleapis.com/token", null, corps));
        String email = "";
        try {  // l'adresse du compte, lue dans le jeton d'identité
            String[] jwt = r.optString("id_token").split("\\.");
            email = new JSONObject(new String(Base64.decode(jwt[1], Base64.URL_SAFE), StandardCharsets.UTF_8)).optString("email");
        } catch (Exception e) { /* pas grave */ }
        acces = r.getString("access_token");
        expire = System.currentTimeMillis() + r.optLong("expires_in", 3600) * 1000;
        SharedPreferences.Editor ed = p.edit().putString("etatConnexion", "").putString("compte", email).remove("fichier").remove("code").remove("verif");
        if (!r.optString("refresh_token").isEmpty()) ed.putString("refresh", r.getString("refresh_token"));
        ed.commit();
        Synchro.maintenant(c);
    }
}
