#!/usr/bin/env python3
"""
Ajoute l'app Android d'un projet dans « Mes Projets ».

    python3 outils/importer_app.py <id> <dossier app> "<Titre>" "<Description>" [--source "dépôt@branche"]

<dossier app> : le dossier « app » d'un projet Android (celui qui contient src/main et build.gradle).
<id>          : nom court en minuscules (ex. looper). Le module est créé dans projets/<id>/.

Ce que fait le script :
  1. copie src/main dans projets/<id>/src/main (le code n'est pas modifié, sauf les noms ci-dessous) ;
  2. préfixe toutes les ressources par « <id>_ » (layouts, textes, styles, images…) pour qu'elles
     n'entrent pas en conflit avec celles des autres projets ;
  3. préfixe les fichiers de réglages (SharedPreferences) pour que chaque projet garde les siens ;
  4. transforme l'app en « bibliothèque » : son écran principal n'a plus d'icône à lui sur le
     téléphone, il est listé dans l'accueil de Mes Projets (titre, icône et description) ;
  5. écrit projets/<id>/build.gradle.kts. Rien à modifier ailleurs : l'accueil trouve le projet tout seul.
"""
import argparse
import os
import re
import shutil
import sys
import xml.etree.ElementTree as ET

ANDROID = "http://schemas.android.com/apk/res/android"
TOOLS = "http://schemas.android.com/tools"
ACTION_PROJET = "fr.meudo.mesprojets.PROJET"
META_DESCRIPTION = "fr.meudo.mesprojets.DESCRIPTION"

# Types de ressources renommés (les identifiants @+id/ ne le sont pas : ils peuvent être partagés sans risque)
TYPES_FICHIERS = {"layout", "drawable", "xml", "mipmap", "raw", "menu", "anim", "animator", "color", "font", "navigation"}
BALISES_VALEURS = {
    "string": "string", "style": "style", "color": "color", "dimen": "dimen", "bool": "bool",
    "integer": "integer", "array": "array", "string-array": "array", "integer-array": "array",
    "plurals": "plurals", "fraction": "fraction",
}


def rnom(nom):
    """Nom d'une ressource tel qu'il apparaît dans R (les points deviennent des _)."""
    return nom.replace(".", "_")


def collecter(res, prefixe):
    """Renomme fichiers et valeurs ; renvoie {type: {ancien nom: nouveau nom}}."""
    table = {}
    for dossier in sorted(os.listdir(res)):
        chemin = os.path.join(res, dossier)
        if not os.path.isdir(chemin):
            continue
        type_ = dossier.split("-")[0]
        if type_ in TYPES_FICHIERS:
            for f in sorted(os.listdir(chemin)):
                base, ext = f.split(".", 1) if "." in f else (f, "")
                if base.startswith(prefixe):
                    continue
                table.setdefault(type_, {})[base] = prefixe + base
                os.rename(os.path.join(chemin, f), os.path.join(chemin, prefixe + f))
        elif type_ == "values":
            for f in os.listdir(chemin):
                if not f.endswith(".xml"):
                    continue
                texte = open(os.path.join(chemin, f), encoding="utf-8").read()
                for m in re.finditer(r'<(string-array|integer-array|[a-z]+)\b[^>]*?\bname="([^"]+)"', texte):
                    balise, nom = m.group(1), m.group(2)
                    if balise == "item":
                        t = re.search(r'\btype="(\w+)"', m.group(0))
                        type_v = t.group(1) if t else None
                    else:
                        type_v = BALISES_VALEURS.get(balise)
                    if type_v and not nom.startswith(prefixe):
                        table.setdefault(type_v, {})[nom] = prefixe + nom
    return table


def remplacer_xml(texte, table):
    # Références @type/nom (sans toucher à @android:…, ?attr/…)
    def ref(m):
        plus, type_, nom = m.group(1) or "", m.group(2), m.group(3)
        nouveau = table.get(type_, {}).get(nom)
        return f"@{plus}{type_}/{nouveau}" if nouveau else m.group(0)
    texte = re.sub(r'@(\+)?([a-z]+)/([A-Za-z0-9_.]+)', ref, texte)
    # Déclarations name="…" dans les fichiers values
    def decl(m):
        balise, avant, nom = m.group(1), m.group(2), m.group(3)
        if balise == "item":
            t = re.search(r'\btype="(\w+)"', m.group(0))
            type_v = t.group(1) if t else None
        else:
            type_v = BALISES_VALEURS.get(balise)
        nouveau = table.get(type_v, {}).get(nom) if type_v else None
        return f'<{balise}{avant}name="{nouveau}"' if nouveau else m.group(0)
    texte = re.sub(r'<(string-array|integer-array|[a-z]+)(\b[^>]*?\b)name="([^"]+)"', decl, texte)
    # parent="NomDeStyle" écrit sans @style/
    def parent(m):
        nouveau = table.get("style", {}).get(m.group(1))
        return f'parent="{nouveau}"' if nouveau else m.group(0)
    texte = re.sub(r'parent="([A-Za-z0-9_.]+)"', parent, texte)
    return texte


def remplacer_code(texte, table, prefixe):
    r_table = {t: {rnom(a): rnom(n) for a, n in noms.items()} for t, noms in table.items()}

    def ref(m):
        type_, nom = m.group(1), m.group(2)
        nouveau = r_table.get(type_, {}).get(nom)
        return f"R.{type_}.{nouveau}" if nouveau else m.group(0)
    texte = re.sub(r'(?<![\w.])R\.([a-z]+)\.(\w+)', ref, texte)
    # Réglages propres au projet : getSharedPreferences("x" / constante PREFS = "x"
    texte = re.sub(r'getSharedPreferences\(\s*"(?!' + re.escape(prefixe) + ')', 'getSharedPreferences("' + prefixe, texte)
    texte = re.sub(r'(\bPREFS\w*\s*(?::\s*String\s*)?=\s*")(?!' + re.escape(prefixe) + ')', r'\g<1>' + prefixe, texte)
    return texte


def a(nom):
    return f"{{{ANDROID}}}{nom}"


def convertir_manifeste(chemin, table, id_):
    ET.register_namespace("android", ANDROID)
    ET.register_namespace("tools", TOOLS)
    arbre = ET.parse(chemin)
    racine = arbre.getroot()
    racine.attrib.pop("package", None)
    appli = racine.find("application")
    if appli is None:
        sys.exit("Manifeste sans <application>")
    theme = appli.get(a("theme"))
    icone = appli.get(a("icon"))
    titre_app = appli.get(a("label"))
    # Ces réglages appartiennent à l'app « Mes Projets » : on les retire de la bibliothèque
    for att in ("icon", "roundIcon", "label", "theme", "allowBackup", "supportsRtl", "usesCleartextTraffic",
                "name", "fullBackupContent", "dataExtractionRules", "networkSecurityConfig"):
        appli.attrib.pop(a(att), None)
    appli.attrib.pop(f"{{{TOOLS}}}targetApi", None)

    principale = None
    for act in appli.findall("activity"):
        if theme and a("theme") not in act.attrib:
            act.set(a("theme"), theme)
        for filtre in list(act.findall("intent-filter")):
            cats = [c.get(a("name")) for c in filtre.findall("category")]
            if "android.intent.category.LAUNCHER" in cats:
                act.remove(filtre)
                principale = act
    if principale is None:
        sys.exit("Aucune activité de lancement (MAIN/LAUNCHER) trouvée dans le manifeste")

    filtre = ET.SubElement(principale, "intent-filter")
    ET.SubElement(filtre, "action", {a("name"): ACTION_PROJET})
    ET.SubElement(filtre, "category", {a("name"): "android.intent.category.DEFAULT"})
    principale.set(a("exported"), "true")
    principale.set(a("label"), f"@string/{id_}_projet_titre")
    if icone:
        principale.set(a("icon"), icone)
    ET.SubElement(principale, "meta-data", {a("name"): META_DESCRIPTION, a("resource"): f"@string/{id_}_projet_description"})

    ET.indent(arbre, space="    ")
    arbre.write(chemin, encoding="utf-8", xml_declaration=True)
    return titre_app


def lire_gradle(dossier_app):
    for nom in ("build.gradle.kts", "build.gradle"):
        p = os.path.join(dossier_app, nom)
        if os.path.exists(p):
            return open(p, encoding="utf-8").read()
    sys.exit("Pas de build.gradle(.kts) dans " + dossier_app)


def bloc(texte, mot):
    """Contenu du bloc « mot { … } » (accolades équilibrées)."""
    m = re.search(r'^\s*' + mot + r'\s*\{', texte, re.M)
    if not m:
        return ""
    i, niveau = m.end(), 1
    debut = i
    while i < len(texte) and niveau:
        niveau += {"{": 1, "}": -1}.get(texte[i], 0)
        i += 1
    return texte[debut:i - 1]


def ecrire_gradle(dest, gradle, namespace):
    kotlin = "kotlin" in gradle
    compose = "plugin.compose" in gradle or "compose = true" in gradle or "compose true" in gradle
    deps = []
    for ligne in bloc(gradle, "dependencies").splitlines():
        l = ligne.strip()
        if not l or l.startswith("//") or re.match(r'(test|androidTest)\w*\(', l) or "testImplementation" in l:
            continue
        # Groovy → Kotlin : implementation 'a:b:c' → implementation("a:b:c")
        g = re.match(r"^(\w+)\s+['\"]([^'\"]+)['\"]$", l)
        if g:
            l = f'{g.group(1)}("{g.group(2)}")'
        deps.append("    " + l)
    plugins = ['    id("com.android.library")']
    if kotlin:
        plugins.append('    id("org.jetbrains.kotlin.android")')
    if compose:
        plugins.append('    id("org.jetbrains.kotlin.plugin.compose")')
    contenu = f'''// Module généré par outils/importer_app.py — app d'origine transformée en bibliothèque.
plugins {{
{chr(10).join(plugins)}
}}

android {{
    namespace = "{namespace}"
    compileSdk = 35

    defaultConfig {{
        minSdk = 26
    }}

    compileOptions {{
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }}
'''
    if kotlin:
        contenu += '''    kotlinOptions {
        jvmTarget = "17"
    }
'''
    if compose:
        contenu += '''    buildFeatures {
        compose = true
    }
'''
    contenu += '''    lint {
        abortOnError = false
    }
}

dependencies {
''' + "\n".join(deps) + "\n}\n"
    open(os.path.join(dest, "build.gradle.kts"), "w", encoding="utf-8").write(contenu)
    return kotlin, compose


def echapper(s):
    return s.replace("&", "&amp;").replace("<", "&lt;").replace("'", "\\'")


def main():
    p = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    p.add_argument("id")
    p.add_argument("dossier_app")
    p.add_argument("titre")
    p.add_argument("description")
    p.add_argument("--source", default="", help="dépôt et branche d'origine, noté dans projets/<id>/ORIGINE.txt")
    p.add_argument("--remplacer", action="store_true", help="écrase le module s'il existe déjà (mise à jour)")
    args = p.parse_args()

    id_ = args.id.lower()
    if not re.fullmatch(r"[a-z][a-z0-9]*", id_):
        sys.exit("L'id doit être en minuscules, sans espace ni tiret (ex. looper)")
    racine = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
    dest = os.path.join(racine, "projets", id_)
    if os.path.exists(dest):
        if not args.remplacer:
            sys.exit(f"projets/{id_} existe déjà (ajoutez --remplacer pour le mettre à jour)")
        shutil.rmtree(dest)

    src_main = os.path.join(args.dossier_app, "src", "main")
    gradle = lire_gradle(args.dossier_app)
    ns = re.search(r'namespace\s*=?\s*["\']([\w.]+)["\']', gradle)
    if not ns:
        sys.exit("namespace introuvable dans le build.gradle")
    namespace = ns.group(1)

    shutil.copytree(src_main, os.path.join(dest, "src", "main"),
                    ignore=shutil.ignore_patterns("build", ".gradle"))
    main_dest = os.path.join(dest, "src", "main")
    res = os.path.join(main_dest, "res")
    prefixe = id_ + "_"
    table = collecter(res, prefixe) if os.path.isdir(res) else {}

    # Titre et description affichés dans l'accueil de Mes Projets
    os.makedirs(os.path.join(res, "values"), exist_ok=True)
    with open(os.path.join(res, "values", f"{prefixe}mesprojets.xml"), "w", encoding="utf-8") as f:
        f.write('<?xml version="1.0" encoding="utf-8"?>\n<resources>\n'
                f'    <string name="{prefixe}projet_titre">{echapper(args.titre)}</string>\n'
                f'    <string name="{prefixe}projet_description">{echapper(args.description)}</string>\n'
                '</resources>\n')

    for dossier, _, fichiers in os.walk(main_dest):
        for f in fichiers:
            chemin = os.path.join(dossier, f)
            if f.endswith(".xml"):
                t = open(chemin, encoding="utf-8").read()
                open(chemin, "w", encoding="utf-8").write(remplacer_xml(t, table))
            elif f.endswith((".java", ".kt")):
                t = open(chemin, encoding="utf-8").read()
                open(chemin, "w", encoding="utf-8").write(remplacer_code(t, table, prefixe))

    convertir_manifeste(os.path.join(main_dest, "AndroidManifest.xml"), table, id_)
    kotlin, compose = ecrire_gradle(dest, gradle, namespace)

    with open(os.path.join(dest, "ORIGINE.txt"), "w", encoding="utf-8") as f:
        f.write(f"Projet : {args.titre}\nSource : {args.source or args.dossier_app}\nPackage : {namespace}\n"
                "Mise à jour : relancer outils/importer_app.py avec --remplacer.\n")
    n = sum(len(v) for v in table.values())
    print(f"✅ projets/{id_} : {namespace}, {n} ressources préfixées"
          f"{', Kotlin' if kotlin else ', Java'}{', Compose' if compose else ''}")


if __name__ == "__main__":
    main()
