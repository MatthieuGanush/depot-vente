package fr.atelier.depotvente;

import android.app.PendingIntent;
import android.appwidget.*;
import android.content.*;
import android.net.Uri;
import android.view.View;
import android.widget.RemoteViews;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import org.json.JSONObject;

/** Le widget : stock en boutique modèle par modèle, bouton −1 pour une vente, montant à facturer. */
public class Widget extends AppWidgetProvider {
    private static final int F = PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE;
    private static final long DELAI_ANNULER = 3 * 60_000L;

    @Override public void onUpdate(Context c, AppWidgetManager m, int[] ids) {
        Synchro.planifier(c);
        if (System.currentTimeMillis() - Donnees.prefs(c).getLong("recu", 0) > 30 * 60_000L) Synchro.maintenant(c);
        redessiner(c);
    }

    @Override public void onReceive(Context c, Intent i) {
        String a = i.getAction() == null ? "" : i.getAction();
        SharedPreferences p = Donnees.prefs(c);
        switch (a) {
            case "vendu": {
                String id = Donnees.ajouterVente(c, i.getStringExtra("boutique"), i.getStringExtra("modele"));
                if (id != null) Synchro.maintenant(c);
                redessiner(c);
                break;
            }
            case "annuler":
                Donnees.annuler(c, p.getString("dernier", ""));
                Synchro.maintenant(c);
                redessiner(c);
                break;
            case "actualiser":
                p.edit().putString("souci", "").putLong("actualise", System.currentTimeMillis()).apply();
                redessiner(c);
                Synchro.maintenant(c);
                break;
            case "boutique":
                p.edit().putString("boutique", Donnees.boutiqueSuivante(Donnees.lire(c), p.getString("boutique", ""))).apply();
                redessiner(c);
                break;
            default: super.onReceive(c, i);
        }
    }

    static void redessiner(Context c) {
        AppWidgetManager m = AppWidgetManager.getInstance(c);
        int[] ids = m.getAppWidgetIds(new ComponentName(c, Widget.class));
        if (ids.length == 0) return;
        RemoteViews v = vue(c);
        for (int id : ids) m.updateAppWidget(id, v);
    }

    private static PendingIntent action(Context c, int code, String action) {
        return PendingIntent.getBroadcast(c, code, new Intent(c, Widget.class).setAction(action), F);
    }

    private static String euro(double x) { return String.format(Locale.FRANCE, "%,.2f €", x).replace(' ', ' '); }

    private static RemoteViews vue(Context c) {
        RemoteViews v = new RemoteViews(c.getPackageName(), R.layout.widget);
        SharedPreferences p = Donnees.prefs(c);
        JSONObject d = Donnees.lire(c);
        Donnees.Etat e = Donnees.etat(d, p.getString("boutique", ""));

        PendingIntent appli = PendingIntent.getActivity(c, 10, new Intent(Intent.ACTION_VIEW, Uri.parse(Donnees.URL_APPLI)), F);
        PendingIntent reglages = PendingIntent.getActivity(c, 11, new Intent(c, Accueil.class), F);
        v.setOnClickPendingIntent(R.id.ouvrir, appli);
        v.setOnClickPendingIntent(R.id.facturer, appli);
        v.setTextViewText(R.id.titre, e.nomBoutique.isEmpty() ? "Dépôt-vente" : e.nomBoutique + (e.nbBoutiques > 1 ? "  ▾" : ""));
        v.setOnClickPendingIntent(R.id.titre, e.nbBoutiques > 1 ? action(c, 1, "boutique") : appli);
        v.setTextViewText(R.id.sous_titre, e.nomBoutique.isEmpty() ? "" : e.enBoutique + " en boutique");
        v.setTextViewText(R.id.facturer, euro(e.aFacturer));
        v.setViewVisibility(R.id.bloc_facturer, e.nomBoutique.isEmpty() ? View.GONE : View.VISIBLE);

        // la liste des modèles ; le bouton −1 de chaque ligne envoie « vendu » avec le modèle
        v.setPendingIntentTemplate(R.id.liste, PendingIntent.getBroadcast(c, 2, new Intent(c, Widget.class).setAction("vendu"),
            PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_MUTABLE));
        RemoteViews.RemoteCollectionItems.Builder b = new RemoteViews.RemoteCollectionItems.Builder().setViewTypeCount(1).setHasStableIds(true);
        int n = 0;
        for (Donnees.Ligne l : e.lignes) {
            RemoteViews r = new RemoteViews(c.getPackageName(), R.layout.ligne);
            r.setInt(R.id.pastille, "setColorFilter", l.teinte);
            r.setTextViewText(R.id.nom, l.nom);
            r.setTextViewText(R.id.detail, detail(l));
            r.setTextViewText(R.id.reste, String.valueOf(l.reste));
            r.setTextColor(R.id.reste, c.getColor(l.reste <= 0 ? R.color.rouge : R.color.texte));
            r.setViewVisibility(R.id.moins, l.reste > 0 ? View.VISIBLE : View.INVISIBLE);
            r.setOnClickFillInIntent(R.id.moins, new Intent().putExtra("boutique", e.boutique).putExtra("modele", l.id));
            b.addItem(l.id.hashCode(), r);
            n++;
        }
        v.setRemoteAdapter(R.id.liste, b.build());
        v.setViewVisibility(R.id.liste, n > 0 ? View.VISIBLE : View.GONE);
        v.setViewVisibility(R.id.vide, n > 0 ? View.GONE : View.VISIBLE);
        if (!Donnees.connecte(c)) { v.setTextViewText(R.id.vide, "Touche ici pour relier le widget à ton Google Drive"); v.setOnClickPendingIntent(R.id.vide, reglages); }
        else if (d == null) { v.setTextViewText(R.id.vide, p.getString("souci", "").isEmpty() ? "Chargement…" : "⚠ " + p.getString("souci", "")); v.setOnClickPendingIntent(R.id.vide, action(c, 3, "actualiser")); }
        else { v.setTextViewText(R.id.vide, "Rien de déposé dans cette boutique"); v.setOnClickPendingIntent(R.id.vide, appli); }

        // pied : « annuler » juste après une vente, sinon l'état de la synchro
        String dernier = p.getString("dernier", "");
        JSONObject mv = d == null || dernier.isEmpty() ? null : d.optJSONObject("mouvements").optJSONObject(dernier);
        if (mv != null && !mv.optBoolean("supprime") && System.currentTimeMillis() - p.getLong("dernierQuand", 0) < DELAI_ANNULER) {
            JSONObject mo = d.optJSONObject("modeles").optJSONObject(mv.optString("modele"));
            v.setTextViewText(R.id.pied, "✓ " + (mo == null ? "" : mo.optString("nom") + " " + mo.optString("couleur")) + " : 1 vendu  ·  ANNULER");
            v.setTextColor(R.id.pied, c.getColor(R.color.accent));
            v.setOnClickPendingIntent(R.id.pied, action(c, 4, "annuler"));
        } else {
            v.setTextViewText(R.id.pied, pied(c));
            v.setTextColor(R.id.pied, c.getColor(R.color.discret));
            v.setOnClickPendingIntent(R.id.pied, action(c, 5, "actualiser"));
        }
        return v;
    }

    /** Sous le nom : la couleur, puis les ventes du modèle (« 5 vendus · 2 à facturer »). */
    private static String detail(Donnees.Ligne l) {
        StringBuilder t = new StringBuilder(l.couleur);
        if (l.vendu > 0) {
            if (t.length() > 0) t.append(" · ");
            t.append(l.vendu).append(l.vendu > 1 ? " vendus" : " vendu");
            if (l.nonFact > 0) t.append(" · ").append(l.nonFact).append(" à facturer");
        }
        if (l.reste <= 0) t.append(" · épuisé");
        return t.toString();
    }

    private static String pied(Context c) {
        SharedPreferences p = Donnees.prefs(c);
        int attente = Donnees.attente(c).length();
        String souci = p.getString("souci", "");
        long recu = p.getLong("recu", 0);
        if (!Donnees.connecte(c)) return "pas encore relié au Drive";
        if (!souci.isEmpty()) return "⚠ " + souci + (attente > 0 ? " · " + attente + " en attente" : "") + "  ⟳";
        if (attente > 0) return attente + " vente" + (attente > 1 ? "s" : "") + " en cours d'envoi…";
        if (p.getLong("actualise", 0) > recu) return "actualisation…";
        return recu == 0 ? "" : "à jour " + quand(recu) + "  ⟳";
    }

    private static String quand(long ms) {
        LocalDateTime q = LocalDateTime.ofInstant(Instant.ofEpochMilli(ms), ZoneId.systemDefault());
        boolean auj = q.toLocalDate().equals(LocalDate.now());
        return q.format(DateTimeFormatter.ofPattern(auj ? "HH:mm" : "d MMM HH:mm", Locale.FRENCH));
    }
}
