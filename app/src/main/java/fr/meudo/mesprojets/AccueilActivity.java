package fr.meudo.mesprojets;

import android.app.Activity;
import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.os.Bundle;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.text.Collator;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Accueil : une carte par projet. La liste n'est écrite nulle part : chaque module de projets/
 * déclare son écran principal avec l'action {@link #ACTION_PROJET}, et l'accueil les retrouve
 * au démarrage. Ajouter un projet = ajouter son module, sans toucher à ce fichier.
 */
public class AccueilActivity extends Activity {

    static final String ACTION_PROJET = "fr.meudo.mesprojets.PROJET";
    static final String META_DESCRIPTION = "fr.meudo.mesprojets.DESCRIPTION";

    /** Un projet trouvé dans l'app. */
    private static final class Projet {
        String titre, description;
        ActivityInfo activite;
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        ScrollView defilement = new ScrollView(this);
        defilement.setFillViewport(true);
        LinearLayout colonne = new LinearLayout(this);
        colonne.setOrientation(LinearLayout.VERTICAL);
        colonne.setPadding(dp(16), dp(28), dp(16), dp(24));
        defilement.addView(colonne);

        TextView titre = texte("Mes Projets", 28, R.color.texte, true);
        colonne.addView(titre);

        List<Projet> projets = trouverProjets();
        TextView sousTitre = texte(projets.size() + " projet" + (projets.size() > 1 ? "s" : ""), 14, R.color.texte_doux, false);
        sousTitre.setPadding(0, dp(2), 0, dp(16));
        colonne.addView(sousTitre);

        for (Projet p : projets) colonne.addView(carte(p));

        if (projets.isEmpty()) {
            colonne.addView(texte("Aucun projet dans cette version de l'app.", 16, R.color.texte_doux, false));
        }

        TextView version = texte("Version " + versionApp(), 12, R.color.texte_doux, false);
        version.setGravity(Gravity.CENTER_HORIZONTAL);
        version.setPadding(0, dp(20), 0, 0);
        colonne.addView(version);

        setContentView(defilement);
    }

    // ---------------------------------------------------------------- projets

    private List<Projet> trouverProjets() {
        PackageManager pm = getPackageManager();
        Intent recherche = new Intent(ACTION_PROJET).setPackage(getPackageName());
        List<ResolveInfo> trouves = pm.queryIntentActivities(recherche, PackageManager.GET_META_DATA);
        List<Projet> projets = new ArrayList<>();
        for (ResolveInfo r : trouves) {
            Projet p = new Projet();
            p.activite = r.activityInfo;
            p.titre = String.valueOf(r.loadLabel(pm));
            p.description = "";
            if (r.activityInfo.metaData != null) {
                int id = r.activityInfo.metaData.getInt(META_DESCRIPTION, 0);
                if (id != 0) {
                    try { p.description = getString(id); } catch (Exception ignored) { }
                }
            }
            projets.add(p);
        }
        Collator ordre = Collator.getInstance(Locale.FRANCE);   // ordre alphabétique, accents compris
        projets.sort((a, b) -> ordre.compare(a.titre, b.titre));
        return projets;
    }

    private View carte(Projet p) {
        LinearLayout ligne = new LinearLayout(this);
        ligne.setOrientation(LinearLayout.HORIZONTAL);
        ligne.setGravity(Gravity.CENTER_VERTICAL);
        ligne.setPadding(dp(14), dp(14), dp(14), dp(14));
        ligne.setBackground(fondCarte());
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(10);
        ligne.setLayoutParams(lp);

        ImageView icone = new ImageView(this);
        icone.setImageDrawable(p.activite.loadIcon(getPackageManager()));
        GradientDrawable rond = new GradientDrawable();
        rond.setCornerRadius(dp(12));
        icone.setBackground(rond);
        icone.setClipToOutline(true);
        ligne.addView(icone, new LinearLayout.LayoutParams(dp(52), dp(52)));

        LinearLayout textes = new LinearLayout(this);
        textes.setOrientation(LinearLayout.VERTICAL);
        textes.setPadding(dp(14), 0, 0, 0);
        textes.addView(texte(p.titre, 18, R.color.texte, true));
        if (!p.description.isEmpty()) {
            TextView d = texte(p.description, 13, R.color.texte_doux, false);
            d.setPadding(0, dp(2), 0, 0);
            textes.addView(d);
        }
        ligne.addView(textes, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        TextView fleche = texte("›", 26, R.color.accent, false);
        fleche.setPadding(dp(8), 0, 0, 0);
        ligne.addView(fleche);

        ligne.setOnClickListener(v -> ouvrir(p));
        ligne.setContentDescription(p.titre);
        return ligne;
    }

    private void ouvrir(Projet p) {
        Intent i = new Intent(ACTION_PROJET);
        i.setComponent(new ComponentName(p.activite.packageName, p.activite.name));
        startActivity(i);
    }

    // ---------------------------------------------------------------- présentation

    private StateListDrawable fondCarte() {
        StateListDrawable fond = new StateListDrawable();
        fond.addState(new int[]{android.R.attr.state_pressed}, arrondi(R.color.carte_appui));
        fond.addState(new int[]{}, arrondi(R.color.carte));
        return fond;
    }

    private GradientDrawable arrondi(int couleur) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(getColor(couleur));
        g.setCornerRadius(dp(16));
        return g;
    }

    private TextView texte(String s, float sp, int couleur, boolean gras) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTextColor(getColor(couleur));
        if (gras) t.setTypeface(Typeface.DEFAULT_BOLD);
        return t;
    }

    private String versionApp() {
        try {
            PackageInfo pi = getPackageManager().getPackageInfo(getPackageName(), 0);
            return pi.versionName;
        } catch (PackageManager.NameNotFoundException e) {
            return "?";
        }
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
