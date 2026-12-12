package fr.atelier.depotvente;

import android.app.Activity;
import android.appwidget.AppWidgetManager;
import android.content.*;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.widget.*;

/** L'appli du widget : relier au Drive, poser le widget, et le mode d'emploi. */
public class Accueil extends Activity {
    private TextView etat;
    private Button connexion;
    private final Handler minuterie = new Handler(Looper.getMainLooper());

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        ScrollView sv = new ScrollView(this);
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        int m = (int) (24 * getResources().getDisplayMetrics().density);
        l.setPadding(m, m * 2, m, m);
        sv.addView(l);

        TextView titre = new TextView(this);
        titre.setText("Dépôt-vente");
        titre.setTextSize(28);
        titre.setTypeface(Typeface.SERIF, Typeface.BOLD);
        l.addView(titre);

        etat = new TextView(this);
        etat.setTextSize(16);
        etat.setPadding(0, m / 2, 0, m / 2);
        l.addView(etat);

        connexion = bouton(l, "Relier à mon Google Drive", x -> {
            if (!Google.identifiantsPresents(this)) { Toast.makeText(this, "Version incomplète : identifiants Google absents", Toast.LENGTH_LONG).show(); return; }
            Google.connecter(this);
        });
        bouton(l, "Poser le widget sur l'écran d'accueil", x -> {
            AppWidgetManager w = getSystemService(AppWidgetManager.class);
            if (!w.isRequestPinAppWidgetSupported() || !w.requestPinAppWidget(new ComponentName(this, Widget.class), null, null))
                Toast.makeText(this, "Appui long sur l'écran d'accueil, puis Widgets, puis Dépôt-vente", Toast.LENGTH_LONG).show();
        });
        bouton(l, "Ouvrir l'appli complète", x -> startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(Donnees.URL_APPLI))));
        bouton(l, "Actualiser", x -> sendBroadcast(new Intent(this, Widget.class).setAction("actualiser")));

        TextView aide = new TextView(this);
        aide.setTextSize(15);
        aide.setPadding(0, m, 0, 0);
        aide.setText("Sur le widget :\n"
            + "•  −1 : un marque-page vendu (enregistré tout de suite dans le Drive)\n"
            + "•  « Annuler » en bas, juste après : si tu t'es trompée\n"
            + "•  le montant en haut : ce qu'il reste à facturer ; le toucher ouvre l'appli complète\n"
            + "•  le nom de la boutique : passer à la suivante (si tu en as plusieurs)\n"
            + "•  le bas : actualiser\n\n"
            + "Le dépôt, le point et les factures se font dans l'appli complète (sur le téléphone ou l'ordinateur).");
        l.addView(aide);
        setContentView(sv);
    }

    private Button bouton(LinearLayout l, String texte, android.view.View.OnClickListener f) {
        Button b = new Button(this);
        b.setText(texte);
        b.setAllCaps(false);
        b.setOnClickListener(f);
        l.addView(b);
        return b;
    }

    private void majEtat() {
        SharedPreferences p = Donnees.prefs(this);
        String ec = p.getString("etatConnexion", ""), compte = p.getString("compte", ""), souci = p.getString("souci", "");
        String t;
        if (ec.equals("en cours")) t = "Connexion en cours dans Chrome…";
        else if (ec.equals("presque")) t = "Connexion presque finie…";
        else if (Donnees.connecte(this)) {
            Donnees.Etat e = Donnees.etat(Donnees.lire(this), p.getString("boutique", ""));
            t = "✓ Relié au Drive" + (compte.isEmpty() ? "" : " (" + compte + ")")
                + (e.nomBoutique.isEmpty() ? "" : "\n" + e.nomBoutique + " : " + e.enBoutique + " marque-pages en boutique")
                + (souci.isEmpty() ? "" : "\n⚠ " + souci);
        } else t = "Pas encore relié au Drive." + (ec.isEmpty() ? "" : "\n⚠ Connexion " + ec)
            + "\nTouche le bouton ci-dessous et choisis le même compte Google que dans l'appli Dépôt-vente.";
        etat.setText(t);
        connexion.setText(Donnees.connecte(this) ? "Changer de compte Google" : "Relier à mon Google Drive");
    }

    private final Runnable boucle = new Runnable() { @Override public void run() { majEtat(); minuterie.postDelayed(this, 1500); } };

    @Override protected void onResume() {
        super.onResume();
        Synchro.planifier(this);
        if (!Donnees.prefs(this).getString("code", "").isEmpty()) new Thread(() -> {
            try { Google.finir(this); }
            catch (Exception e) { Donnees.prefs(this).edit().putString("etatConnexion", "échec : " + e.getMessage()).apply(); }
        }).start();
        else if (Donnees.connecte(this)) Synchro.maintenant(this);
        Widget.redessiner(this);
        minuterie.post(boucle);
    }

    @Override protected void onPause() { super.onPause(); minuterie.removeCallbacks(boucle); }
}
