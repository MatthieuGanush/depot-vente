package fr.atelier.depotvente;

import android.app.job.*;
import android.content.ComponentName;
import android.content.Context;
import android.util.Log;

/** Échange avec le Drive : toutes les 30 min environ, et tout de suite après chaque vente. */
public class Synchro extends JobService {
    static void planifier(Context c) {
        JobScheduler js = c.getSystemService(JobScheduler.class);
        if (js.getPendingJob(1) != null) return;
        js.schedule(new JobInfo.Builder(1, new ComponentName(c, Synchro.class))
            .setPeriodic(30 * 60 * 1000L).setPersisted(true).setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY).build());
    }

    static void maintenant(Context c) {
        c.getSystemService(JobScheduler.class).schedule(new JobInfo.Builder(2, new ComponentName(c, Synchro.class))
            .setExpedited(true).setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY).build());
    }

    @Override public boolean onStartJob(JobParameters p) {
        new Thread(() -> {
            String souci = "";
            boolean reessayer = false;
            try { Donnees.synchroniser(this); }
            catch (Donnees.Souci e) { souci = e.getMessage(); }
            catch (Exception e) {
                souci = "Drive injoignable";
                reessayer = p.getJobId() == 2 && Donnees.attente(this).length() > 0;  // une vente attend : on réessaie plus tard
                Log.w("DepotVente", "synchro", e);
            }
            Donnees.prefs(this).edit().putString("souci", souci).apply();
            Widget.redessiner(this);
            jobFinished(p, reessayer);
        }).start();
        return true;
    }

    @Override public boolean onStopJob(JobParameters p) { return true; }
}
