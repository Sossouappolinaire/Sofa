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
