# Correction : soprano → harmonie à quatre voix

La séparation audio transcrit uniquement la mélodie supérieure du chant : notes du soprano, attaques, durées et silences. Le mode « Source » indique si le fichier contient un chœur ou un soliste ; les deux modes alimentent le même soprano.

**L'IA intervient ensuite pour trouver les trois autres voix.** Si la licence IA est active (clé Claude ou Groq déjà utilisée par Import), `SopranoAiHarmonizer` envoie à l'IA la mélodie du soprano (hauteurs, durées, silences) et la tonalité, en 4 envois au minimum (au plus 40 notes par envoi, 4 notes au moins) pour éviter l’erreur « texte trop long » ; l'IA répond avec l'Alto, le Ténor et la Basse. Le code contrôle chaque accord (ordre S > A > T > B, tessitures, écarts) : une note refusée, une réponse illisible ou une panne réseau est remplacée par le cours local, note par note. Le soprano n'est jamais modifié et les silences restent alignés. La provenance « IA » est enregistrée avec la séparation (faux par défaut pour les anciennes).

Sans licence IA, le cours d'harmonie local (`SopranoHarmonizer`) propose Alto, Ténor et Basse à partir du soprano et de la tonalité estimée : accords de la gamme, tessitures, ordre des voix, mouvements mélodiques et pénalités pour les quintes/octaves parallèles. Il fonctionne sans connexion. Les trois voix produites sont des **propositions d'harmonisation**, et non une restitution garantie de l'arrangement original : une mélodie seule ne détermine pas un accompagnement unique.

Les quatre parties partagent la même grille rythmique, en mesures de quatre temps, avec subdivisions au quart de temps. Les pauses initiales, intermédiaires et finales sont conservées sur cette grille. Import permet toujours la correction, la lecture de chaque voix et des quatre voix ; l'export PDF reste disponible. Les anciennes séparations restent lisibles.

## Limites à connaître

- Dans un enregistrement de chœur mélangé, la ligne supérieure détectée peut être une autre voix lorsque le soprano se tait. Pour un résultat plus fiable, utilisez une piste de soprano isolée.
- Tempo, tonalité et rythme sont estimés. Les notes très brèves, le rubato et les mesures autres que 4/4 peuvent demander une correction dans Import.
- Les trois voix proposées suivent le rythme du soprano, y compris ses silences ; elles ne reconstituent pas des entrées indépendantes absentes de la source.

## Vérification

Avec Java 17 : `bash tests/run-tests.sh`.
Les tests vérifient la ligne soprano seule, les quatre voix, les hauteurs du soprano inchangées, les notes répétées, les silences, l'alignement, le mineur, une phrase courte et un parcours sur audio synthétique.

## Construction Android

Le projet conserve son organisation d'origine. Le workflow `.github/workflows/build-solfege-apk.yml` organise les fichiers et construit l'APK dans GitHub Actions. Ce ZIP contient le code source, pas un APK. La construction Android complète et l'essai sur téléphone/MVSEP ne sont pas certifiés par les tests Java isolés.

## Correction des faux silences (« 0 »)

Avant : tout trou de détection de 70 ms ou plus entre deux notes du soprano était écrit comme au moins une subdivision de silence (`0`), soit ~160 ms à 95 bpm. Les coupures dues aux consonnes, au vibrato ou au souffle produisaient donc des `0` partout, dans les quatre voix. Maintenant, `VoiceSplitter.fromSoprano` n'écrit un silence que si le trou dure au moins une demi-temps (et 0,25 s) ; sinon la note précédente est prolongée jusqu'à la suivante. Les vrais silences, y compris initiaux et finaux, restent des `0`.

## Notation : le tiret est une prolongation

`-` prolonge la note précédente (comme `_`, toujours accepté). Le silence s'écrit `0` ou par un temps vide. La séparation écrit désormais les tenues avec `-` (`d':-:-:-`). Les cages doivent totaliser 4 ou 2 temps (contrôle à la lecture dans Import).

## Notation : le dernier « - » d'une mesure est un silence

Un `-` seul sur le **dernier temps d'une mesure** n'est plus une prolongation : la note tenue s'arrête avant et ce temps est un silence (`d':-:-:-|` = `d'` tenu 3 temps, puis silence). Le temps garde sa place, la mesure reste à 4 temps. Pour tenir la note jusqu'au bout de la mesure (et au-delà), on écrit `_` ou `=` sur le dernier temps (`d':-:-:_`). La séparation écrit désormais `_` pour une tenue sur le dernier temps.

## PDF dans le dossier de l'application

Les PDF exportés sont maintenant enregistrés dans `SolfegeMaster/pdf/` (même dossier que la licence et les chants, conservé après désinstallation). L'accès aux fichiers doit être autorisé une fois ; sans cette autorisation, le PDF va comme avant dans Téléchargements. Le bouton « Ouvrir » passe par un FileProvider (`file_paths.xml`, déplacé dans `res/xml` par le workflow).

## Sauver la séparation, PDF sous le nom donné

- **« 💾 Sauver la séparation (hors ligne) »** (bouton sous le résultat, et dans le menu de chaque chanson de la liste) : demande un nom puis range les 4 voix, la tonalité et le tempo dans `SolfegeMaster/separations/<nom>.json`. La liste « Chansons déjà séparées » lit aussi ce dossier : on rouvre la chanson dans Import sans connexion, même après une réinstallation. Un même nom remplace la version précédente ; « Supprimer » (avec confirmation) efface aussi le fichier du dossier.
- **PDF :** le champ « Nom du PDF » donne le titre et le nom du fichier. On peut enregistrer autant de fois qu'on veut : chaque PDF est créé sous le nom donné, et si ce nom existe déjà on ajoute (2), (3)… pour ne rien écraser.

## Vérification du code : erreurs corrigées (sauvegarde et PDF)

- **PDF écrasé (Android 9 et moins)** : sans dossier SolfegeMaster, le PDF remplaçait le précédent du même nom. Il passe maintenant par `uniqueFile` : nom donné, puis (2), (3)… Le bouton « Ouvrir » fonctionne aussi dans ce cas.
- **PDF à moitié écrit** : si l'écriture échoue, le fichier incomplet est supprimé.
- **Page PDF restée ouverte** après une erreur de dessin : elle est refermée proprement avant la fermeture du document.
- **Séparations du dossier invisibles après autorisation / réinstallation** : à la reprise de l'appli, les listes (Séparer et Import) sont relues dès que l'accès aux fichiers est accordé.
- **Écriture du JSON** : l'ancien fichier n'est plus supprimé avant que le nouveau soit en place.
- **Noms de fichier** : plus de nom commençant ou finissant par un point (« .. », fichier caché).
- Boutons PDF / Sauver masqués pendant une nouvelle séparation ; message du PDF indiquant le vrai emplacement (dossier ou Téléchargements).
